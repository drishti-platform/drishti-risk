/*
 * Drishti Risk · market and counterparty risk as engines.
 *
 * Copyright (c) 2026 Ashutosh Sinha <ajsinha@gmail.com>.
 * All rights reserved.
 *
 * PROPRIETARY AND CONFIDENTIAL.
 *
 * This file is the confidential and proprietary property of Ashutosh Sinha.
 * Unauthorised copying, use, modification, distribution or disclosure of this
 * file, via any medium, is strictly prohibited except with the express prior
 * written permission of the copyright holder.
 *
 * See the LICENSE file in the root of this repository for the full terms.
 */
package com.ash.drishtiplatform.risk.market.engine;

import com.ash.drishtiplatform.api.engine.Control;
import com.ash.drishtiplatform.api.engine.EngineException;
import com.ash.drishtiplatform.api.engine.EngineException.Kind;
import com.ash.drishtiplatform.api.engine.Filter;
import com.ash.drishtiplatform.api.engine.InputTable;
import com.ash.drishtiplatform.risk.kernel.scope.PositionRules;
import com.ash.drishtiplatform.risk.kernel.vector.ParallelSums;
import com.ash.drishtiplatform.risk.kernel.vector.RowStore;
import com.ash.drishtiplatform.risk.kernel.vector.VectorStore;
import com.ash.drishtiplatform.risk.market.calc.CurrencyBook;
import com.ash.drishtiplatform.risk.market.calc.CurrencyTotals;
import com.ash.drishtiplatform.risk.market.calc.ScenarioFx;
import com.ash.drishtiplatform.risk.market.calc.VarBook;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.function.IntFunction;

/**
 * Builds one book: the date's rows of one scenario set, cut to the newest N scenarios, in USD or converted to the reporting currency,
 * seen through one visibility. The steps are Drishti's (its loader as its goldens drive it: scenario PVs to P&amp;L through the scenario
 * FX, the position rules, the hierarchies over promoted columns, then the currency conversion), on the moved classes, unchanged.
 */
final class MarketBooks {

    /** What a book is made of; equal keys give the same bits ({@code matured}: the book of the date's matured records). */
    record Key(String set, int window, String currency, String visibility, boolean matured) {}

    /** A built book, with the scenario dates and FX of its window, and what the session derives from it ({@link MarketDerived}). */
    record Built(VarBook book, List<LocalDate> scenarios, ScenarioFx fx, MarketDerived derived) {

        Built(VarBook book, List<LocalDate> scenarios, ScenarioFx fx, com.ash.drishtiplatform.quant.var.VarCalc calc) {
            this(book, scenarios, fx, new MarketDerived(book, calc));
        }
    }

    private MarketBooks() {
    }

    /**
     * Null when the set is unknown or its FX is missing; the caller answers NOT_FOUND. The vector inputs are read in one pass each, every
     * row straight into the builder (its texts resolved to the builder's columns once per row, its vector converted or cut into one
     * scratch row the builder copies): nothing delivered is kept after the build.
     */
    static Built build(MarketDay day, MarketDay.ScenarioSet set, int window, String currency, Filter pvSee, Filter pnlSee, MarketOptions o,
            ParallelSums sums, java.time.Clock clock, Images images, String visibility, Control control) throws EngineException {
        return build(day, set, window, currency, pvSee, pnlSee, o, sums, clock, images, visibility, false, control);
    }

    /**
     * The same, or ({@code matured}) the book of the date's matured records instead (Drishti's matured-items switch: VarIntake leaves a
     * record out of the book when its status is live and its {@code MATURITY_DATE} is before the date, or its status is {@code MATURED};
     * VarMaturedItems keeps each such record's USD vector as float32 and VarLoader.maturedBook builds their own book on the heap with the
     * date's hierarchies and no limits). A matured record with a short vector or a currency without FX is not kept, as in-tree.
     */
    static Built build(MarketDay day, MarketDay.ScenarioSet set, int window, String currency, Filter pvSee, Filter pnlSee, MarketOptions o,
            ParallelSums sums, java.time.Clock clock, Images images, String visibility, boolean matured, Control control) throws EngineException {
        List<LocalDate> scen = set.dates();
        int w = window <= 0 || window > scen.size() ? scen.size() : window;
        List<ScenarioFx.Rates> rates = new ArrayList<>();
        for (MarketDay.Fx f : day.fx) {
            if (set.id().equals(f.set())) {
                rates.add(new ScenarioFx.Rates(f.currency(), f.rate(), f.rates(), "supplied"));
            }
        }
        ScenarioFx fx = new ScenarioFx(scen.size(), rates);
        int from = scen.size() - w;
        List<LocalDate> cut = List.copyOf(scen.subList(from, scen.size()));
        List<ScenarioFx.Rates> cutRates = new ArrayList<>();
        for (ScenarioFx.Rates r : rates) {
            cutRates.add(new ScenarioFx.Rates(r.currency(), r.base(), Arrays.copyOfRange(r.scenarios(), from, r.scenarios().length), "supplied"));
        }
        ScenarioFx wfx = new ScenarioFx(w, cutRates);
        String label = set.id() + (w == scen.size() ? "" : "/" + w);
        BookBuild heap = store -> {
            VarBook.Builder b = new VarBook.Builder(day.date, label, cut, store.apply(cut.size())).clock(clock);
            b.columnHierarchies(o.hierarchies(), matured ? java.util.Map.of() : day.nodeLimits);
            b.currencyRates(c -> wfx.rates(c).orElse(null));
            PositionRules rules = o.positions();
            Adder add = new Adder(b, rules, w, matured, day.date);
            // both inputs' plain columns first: a date that is not one run is refused before a vector of it is read
            MarketRunChecks checks = new MarketRunChecks(day.date);
            Map<MarketDay.Vectors, MarketRows> read = new java.util.LinkedHashMap<>();
            for (MarketDay.Vectors v : List.of(MarketDay.PV_INPUT, MarketDay.PNL_INPUT)) {
                if (day.vectors(v) != null) {
                    read.put(v, MarketRows.read(day.vectors(v), v, checks, control));
                }
            }
            checks.verify(day, read, control);
            InputTable pvIn = day.vectors(MarketDay.PV_INPUT);
            if (pvIn != null) {
                MarketRows rows = read.remove(MarketDay.PV_INPUT);
                double[] pnl = new double[scen.size()];
                rows.eachVector(pvIn, MarketDay.PV_INPUT.vector(), control, (n, p, len) -> {
                    consistent(day, set, n.text("SCENARIO_SET_ID"));
                    if (!ofSet(set, n) || !kept(n, rules, day.date, matured) || !visible(pvSee, n) || add.failed(n, len)
                            || !usable(day, set, n, MarketDay.PV_INPUT, p, len, matured)) {
                        return;
                    }
                    ScenarioFx.Rates r = fx.rates(n.text("CURRENCY")).orElse(null);
                    if (r == null) {
                        if (matured) {
                            return;                                         // a matured record without FX is not kept (the method's comment)
                        }
                        throw noRates(day, set, fx, n);
                    }
                    ScenarioFx.pnlFromPv(n.number("BASE_PV"), p, len, r, pnl);
                    add.row(n, pnl, len, n.number("BASE_PV") * r.base(), n.text("CURRENCY"));
                });
            }
            InputTable pnlIn = day.vectors(MarketDay.PNL_INPUT);
            if (pnlIn != null) {
                MarketRows rows = read.remove(MarketDay.PNL_INPUT);
                double[] usd = new double[scen.size()];
                rows.eachVector(pnlIn, MarketDay.PNL_INPUT.vector(), control, (n, v, len) -> {
                    consistent(day, set, n.text("SCENARIO_SET_ID"));
                    if (!ofSet(set, n) || !kept(n, rules, day.date, matured) || !visible(pnlSee, n) || add.failed(n, len)
                            || !usable(day, set, n, MarketDay.PNL_INPUT, v, len, matured)) {
                        return;
                    }
                    ScenarioFx.Rates r = fx.rates(n.text("CURRENCY")).orElse(null);
                    if (r == null) {
                        if (matured) {
                            return;
                        }
                        throw noRates(day, set, fx, n);
                    }
                    if (ScenarioFx.USD.equals(r.currency())) {
                        add.row(n, v, len, n.number("PV"), null);
                        return;
                    }
                    // each scenario's P&L at that scenario's FX into USD, the PV at today's (the host's own loader, VarIntake): approximate,
                    // the currency move inside the trade is already in the supplier's vector
                    for (int j = 0; j < len; j++) {
                        usd[j] = v[j] * r.at(j);
                    }
                    add.row(n, usd, len, n.number("PV") * r.base(), null);
                });
            }
            control.progress(0.9, "building the book of " + label);
            return b.build(sums);
        };
        // the mapped tier: the book's rows and aggregates in the host's kept image (found, or built once, its rows in the host's scratch, and written)
        String tag = "|" + label + "|" + visibility;
        if (matured) {
            return new Built(heap.build(HEAP), cut, wfx, o.calc());       // USD, on the heap (VarLoader.maturedBook)
        }
        VarBook usd = o.float32Rows() ? images.book("book|USD" + tag, heap) : heap.build(HEAP);
        if (currency == null || currency.isBlank() || "USD".equalsIgnoreCase(currency)) {
            return new Built(usd, cut, wfx, o.calc());
        }
        ScenarioFx.Rates rep = wfx.rates(currency).orElse(null);
        if (rep == null) {
            usd.close();
            return null;
        }
        // converted from the USD book's float32 rows (as the host's mapped tier converts), kept as its own image
        BookBuild convert = store -> CurrencyBook.convert(usd, rep, new VarBook.Builder(day.date, label, cut, store.apply(cut.size())).clock(clock),
                sums).book();
        VarBook converted = o.float32Rows() ? images.book("book|" + currency.toUpperCase(java.util.Locale.ROOT) + tag, convert) : convert.build(HEAP);
        usd.close();
        return new Built(converted, cut, wfx, o.calc());
    }

    /**
     * Refuses the date (ENG-3006: the date's inputs are inconsistent, as the host's own loader refuses it) when a vector row belongs to a
     * scenario set that is neither the book's set nor a stress set the date declares: "vectors of the scenario set X beside the date's
     * set Y". The rows of a declared stress set are the stress book's, left out of the normal book (and, in the stress book, the normal
     * set's rows are left out); a row without a set id is {@link #usable}'s to refuse.
     */
    static void consistent(MarketDay day, MarketDay.ScenarioSet set, String rowSet) throws EngineException {
        if (rowSet == null || rowSet.isBlank() || rowSet.equals(set.id()) || set.stress()) {
            return;
        }
        MarketDay.ScenarioSet other = day.set(rowSet);
        if (other != null && other.stress()) {
            return;
        }
        throw new EngineException("ENG-3006", Kind.REFUSED, "the inputs of " + day.date + " are inconsistent: vectors of the scenario set " + rowSet
                + " beside the date's set " + set.id(), Map.of("date", String.valueOf(day.date), "vector-set", rowSet, "date-set", set.id()), null);
    }

    /** A row of the set, or of no set at all: which set's scenarios its values are of is then unknown ({@link #usable}). */
    private static boolean ofSet(MarketDay.ScenarioSet set, MarketRows.Row n) {
        String own = n.text("SCENARIO_SET_ID");
        return own == null || own.equals(set.id());
    }

    /**
     * Whether a row of the book can be used. A row without its key, its trade, its set, its vector or (scenario PVs) its BASE_PV, with a
     * vector of another length than the set's dates, or with a value that is not a finite number, refuses the date (ENG-3006) and names the
     * row, the trade, what it has and what is needed. The matured records' book keeps only the records it can use: there it is left out.
     */
    private static boolean usable(MarketDay day, MarketDay.ScenarioSet set, MarketRows.Row n, MarketDay.Vectors input, double[] v, int length, boolean matured)
            throws EngineException {
        String what = input == MarketDay.PV_INPUT ? "scenario PVs" : "scenario P&Ls";
        int need = set.dates().size();
        String why;
        if (n.key() == null) {
            why = "has no " + input.key() + " and every row needs one";
        } else if (tradeKey(n) == null) {
            why = "has no TRADE_ID and no POSITION_ID and every row needs one of them";
        } else if (n.text("SCENARIO_SET_ID") == null) {
            why = "has no SCENARIO_SET_ID and its " + what + " need one (the date's set is " + set.id() + ")";
        } else if (length < 0) {
            why = "has no " + what + " (" + input.vector() + ") and the scenario set " + set.id() + " needs " + need + ", or the STATUS failed";
        } else if (FAILED.equalsIgnoreCase(n.text("STATUS"))) {
            why = "has the STATUS failed and " + length + " " + what + ": a failed row carries none";
        } else if (length != need) {
            why = "has " + length + " " + what + " and the scenario set " + set.id() + " needs " + need;
        } else if (input == MarketDay.PV_INPUT && !Double.isFinite(n.number("BASE_PV"))) {
            why = (Double.isNaN(n.number("BASE_PV")) ? "has no BASE_PV" : "has the BASE_PV " + n.number("BASE_PV")) + " and its " + what
                    + " need a finite one to give a P&L";
        } else {
            double sum = 0;
            for (int j = 0; j < length; j++) {
                sum += v[j] * 0;                                        // 0 for finite numbers, NaN once one is not
            }
            if (sum == 0) {
                return true;
            }
            int j = 0;
            while (Double.isFinite(v[j])) {
                j++;
            }
            why = "has " + v[j] + " under the scenario " + set.dates().get(j) + " of the set " + set.id() + " and every scenario needs a finite number";
        }
        if (matured) {
            return false;
        }
        String trade = String.valueOf(tradeKey(n));
        throw new EngineException("ENG-3006", Kind.REFUSED, "the inputs of " + day.date + " are inconsistent: " + (n.key() == null ? "a row of "
                + input.name() : n.key()) + ": the trade " + trade + " " + why, Map.of("date", String.valueOf(day.date), "trade", trade, "date-set", set.id()), null);
    }

    /** The STATUS of a row its pricer could not value: it carries no vector, and its trade is in no figure, counted ({@link VarBook#failed}). */
    private static final String FAILED = "failed";

    /** The refusal of a row whose currency has no rates on the set: its P&amp;L in USD is unknown, and a VaR without the trade is wrong. */
    private static EngineException noRates(MarketDay day, MarketDay.ScenarioSet set, ScenarioFx fx, MarketRows.Row n) {
        String ccy = n.text("CURRENCY");
        String trade = String.valueOf(tradeKey(n));
        String why = ccy == null ? "the trade " + trade + " has no CURRENCY and its values on the set " + set.id() + " need one"
                : "the trade " + trade + " is in " + ccy + " and the scenario set " + set.id() + " has no rates for it (fx-scenario)";
        String note = ccy == null ? null : fx.notes().stream().filter(x -> x.regionMatches(true, 0, ccy + ":", 0, ccy.length() + 1)).findFirst().orElse(null);
        return new EngineException("ENG-3006", Kind.REFUSED, "the inputs of " + day.date + " are inconsistent: " + n.key() + ": " + why
                + (note == null ? "" : "; " + note), Map.of("date", String.valueOf(day.date), "trade", trade, "currency", String.valueOf(ccy), "date-set", set.id()), null);
    }

    /** The rows of a heap book: float64 chunks on the heap, as the heap tier and the matured book have always held them. */
    static final IntFunction<RowStore> HEAP = w -> new VectorStore.Builder(w, MarketOptions.ROWS_PER_CHUNK, Long.MAX_VALUE);

    /**
     * Builds a book (its rows read from the inputs, or converted from another book) gathering its rows in the store {@code rows} makes
     * for a width: the heap ({@link #HEAP}), or the host's scratch rows when the book goes into a kept image ({@link MarketImage#rows}).
     */
    @FunctionalInterface
    interface BookBuild {
        VarBook build(IntFunction<RowStore> rows) throws EngineException;
    }

    /** The session's kept books: the image of {@code name} found, or built once (its rows in the host's scratch) and written; the book read from it. */
    @FunctionalInterface
    interface Images {
        VarBook book(String name, BookBuild build) throws EngineException;
    }

    /**
     * A USD limit (var-limit) in the reporting currency, as a converted book holds its nodes' limits: the limit over the currency's base
     * rate (USD per unit); NaN stays NaN, and USD or no currency is the limit itself. Null when the currency has no rate on the set.
     */
    static Double limitIn(Built b, String currency, Double usd) {
        if (usd == null || currency == null || currency.isBlank() || "USD".equalsIgnoreCase(currency)) {
            return usd;
        }
        ScenarioFx.Rates rep = b.fx().rates(currency.toUpperCase(java.util.Locale.ROOT)).orElse(null);
        return rep == null ? null : Double.isNaN(usd) ? usd : usd / rep.base();
    }

    /** The id a row is kept under in the book: its trade, else (a position sent whole) its position. */
    static String tradeKey(MarketRows.Row n) {
        String trade = n.text("TRADE_ID");
        return trade != null ? trade : n.text("POSITION_ID");
    }

    /**
     * Whether a row belongs in the book ({@code matured} false: a live status and no {@code MATURITY_DATE} before the date, VarIntake's
     * live rule) or in the matured records' book ({@code matured} true: a live status past its maturity, or the status {@code MATURED}).
     */
    static boolean kept(MarketRows.Row n, PositionRules rules, LocalDate date, boolean matured) {
        String status = n.text("TRADE_STATUS");
        boolean past = pastMaturity(n.text("MATURITY_DATE"), date);
        return matured ? rules.live(status) && past || "MATURED".equalsIgnoreCase(status) : rules.live(status) && !past;
    }

    /** A maturity (its first 10 characters an ISO date) before the date; a missing or unreadable one is not. */
    static boolean pastMaturity(String maturity, LocalDate date) {
        if (maturity == null || maturity.length() < 10) {
            return false;
        }
        try {
            return LocalDate.parse(maturity.substring(0, 10)).isBefore(date);
        } catch (java.time.format.DateTimeParseException e) {
            return false;
        }
    }

    private static boolean visible(Filter see, MarketRows.Row n) {
        return see == Filter.ALL || see.test(n::text);
    }

    /**
     * Adds rows exactly as Drishti's loader under its goldens adds them (the position rules, the record's own currency, the newest
     * {@code window} scenarios of each vector), the builder's text columns resolved to their positions once.
     */
    private static final class Adder {
        private final VarBook.Builder b;
        private final PositionRules rules;
        private final int window;
        private final List<String> cols;
        private final int currency;
        private final int position;
        private final int rule;
        private final int instrument;
        private final int security;
        private final int pvCurrency;
        private final double[] scratch;
        /** The matured records' book: each vector kept as float32 (VarMaturedItems), one that cannot be used left out rather than refused. */
        private final boolean matured;
        private final LocalDate date;

        Adder(VarBook.Builder b, PositionRules rules, int window, boolean matured, LocalDate date) {
            this.matured = matured;
            this.date = date;
            this.b = b;
            this.rules = rules;
            this.window = window;
            this.cols = b.textColumns();
            this.currency = cols.indexOf("CURRENCY");
            this.position = cols.indexOf("POSITION_ID");
            this.rule = cols.indexOf("POSITION_RULE");
            this.instrument = cols.indexOf("INSTRUMENT_ID");
            this.security = cols.indexOf("SECURITY_ID");
            this.pvCurrency = cols.indexOf(CurrencyTotals.COLUMN);
            this.scratch = new double[window];
        }

        /** True when the pricer says the row failed (no vector): its trade is counted and in no figure (of the matured records: left out). */
        boolean failed(MarketRows.Row n, int length) {
            if (length >= 0 || !FAILED.equalsIgnoreCase(n.text("STATUS"))) {
                return false;
            }
            if (!matured) {
                b.trade(tradeKey(n), null, -1, null, null);
            }
            return true;
        }

        /** One row: {@code v[0..length)} its vector (read now, not kept), its PV in USD and the currency its PVs came in. */
        void row(MarketRows.Row n, double[] v, int length, double pvUsd, String pvCcy) throws EngineException {
            System.arraycopy(v, length - window, scratch, 0, window);  // the newest window scenarios; the builder copies the row
            if (matured) {
                for (int j = 0; j < window; j++) {
                    scratch[j] = (float) scratch[j];                    // as VarMaturedItems keeps a matured record's vector
                }
            }
            String[] texts = new String[cols.size()];
            for (int c = 0; c < texts.length; c++) {
                texts[c] = n.text(cols.get(c));
            }
            String own = n.text("TRADE_CURRENCY");
            if (own != null) {
                texts[currency] = own;
            }
            String trade = n.text("TRADE_ID");
            if (trade == null) {
                trade = n.text("POSITION_ID");                          // a position sent whole: never derived
                texts[position] = trade;
                texts[rule] = VarBook.SUPPLIED;
                texts[instrument] = n.text("SECURITY_ID") != null ? n.text("SECURITY_ID") : trade;
                texts[security] = n.text("SECURITY_ID");
            } else {
                PositionRules.Derived d = rules.derive(trade, n.text("TT_BOOK"), n.text("PRODUCT_GROUP"), n.text("PRODUCT_TYPE"), n::text);
                texts[position] = d.positionId();
                texts[rule] = d.rule();
                texts[instrument] = d.instrumentId();
                texts[security] = d.securityId();
            }
            texts[pvCurrency] = pvCcy;
            try {
                b.trade(trade, scratch, window, texts, new double[] {n.number("QUANTITY"), pvUsd});
            } catch (VarBook.DuplicateTrade e) {
                throw MarketRunChecks.twice(date, e.tradeId());
            }
        }
    }
}
