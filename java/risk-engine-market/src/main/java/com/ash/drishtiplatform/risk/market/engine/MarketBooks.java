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
import com.ash.drishtiplatform.risk.kernel.vector.MappedMatrix;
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
            Adder add = new Adder(b, rules, w, matured, day.date, sums);
            // both inputs' plain columns first: a date that is not one run is refused before a vector of it is read
            MarketRunChecks checks = new MarketRunChecks(day.date);
            Map<MarketDay.Vectors, MarketRows> read = new java.util.LinkedHashMap<>();
            for (MarketDay.Vectors v : List.of(MarketDay.PV_INPUT, MarketDay.PNL_INPUT)) {
                if (day.vectors(v) != null) {
                    read.put(v, MarketRows.read(day.vectors(v), v, checks, control));
                }
            }
            checks.verify(day, read, control);
            distinct(day, set, read.values(), rules, matured);
            InputTable pvIn = day.vectors(MarketDay.PV_INPUT);
            if (pvIn != null) {
                MarketRows rows = read.get(MarketDay.PV_INPUT);
                add.from(rows, true);
                double[] pnl = new double[scen.size()];
                rows.eachVector(pvIn, MarketDay.PV_INPUT.vector(), control, (n, p, len) -> {
                    consistent(day, set, n.text("SCENARIO_SET_ID"));
                    if (!ofSet(set, n) || !kept(n, rules, day.date, matured) || !visible(pvSee, n) || add.failed(n, len)
                            || !add.usable(day, set, n, MarketDay.PV_INPUT, p, len)) {
                        return;
                    }
                    String written = com.ash.drishtiplatform.quant.var.VarRows.currencyFault(n.text("CURRENCY"));
                    ScenarioFx.Rates r = written != null ? null : fx.rates(n.text("CURRENCY")).orElse(null);
                    if (r == null) {
                        add.leave(MarketDay.PV_INPUT, n, written != null ? written : noRates(set, fx, n));
                        return;
                    }
                    ScenarioFx.pnlFromPv(n.number("BASE_PV"), p, len, r, pnl);
                    add.row(n, pnl, len, n.number("BASE_PV") * r.base());
                });
            }
            InputTable pnlIn = day.vectors(MarketDay.PNL_INPUT);
            if (pnlIn != null) {
                MarketRows rows = read.get(MarketDay.PNL_INPUT);
                add.from(rows, false);
                double[] usd = new double[scen.size()];
                rows.eachVector(pnlIn, MarketDay.PNL_INPUT.vector(), control, (n, v, len) -> {
                    consistent(day, set, n.text("SCENARIO_SET_ID"));
                    if (!ofSet(set, n) || !kept(n, rules, day.date, matured) || !visible(pnlSee, n) || add.failed(n, len)
                            || !add.usable(day, set, n, MarketDay.PNL_INPUT, v, len)) {
                        return;
                    }
                    String written = com.ash.drishtiplatform.quant.var.VarRows.currencyFault(n.text("CURRENCY"));
                    ScenarioFx.Rates r = written != null ? null : fx.rates(n.text("CURRENCY")).orElse(null);
                    if (r == null) {
                        add.leave(MarketDay.PNL_INPUT, n, written != null ? written : noRates(set, fx, n));
                        return;
                    }
                    if (ScenarioFx.USD.equals(r.currency())) {
                        add.row(n, v, len, n.number("PV"));
                        return;
                    }
                    // each scenario's P&L at that scenario's FX into USD, the PV at today's (the host's own loader, VarIntake): approximate,
                    // the currency move inside the trade is already in the supplier's vector
                    for (int j = 0; j < len; j++) {
                        usd[j] = v[j] * r.at(j);
                    }
                    add.row(n, usd, len, n.number("PV") * r.base());
                });
            }
            add.finish(set);
            read.clear();
            control.progress(0.9, "building the book of " + label);
            return b.build(sums);
        };
        // the mapped tier: the book's rows and aggregates in the host's kept image (found, or built once, its rows in the host's scratch, and written)
        // each form of the rows is an image of its own name, besides what its header says
        String tag = "|" + label + "|" + visibility + (o.keptRows() == MappedMatrix.Type.FLOAT64 ? "|float64" : "");
        if (matured) {
            return new Built(heap.build(HEAP), cut, wfx, o.calc());       // USD, on the heap (VarLoader.maturedBook)
        }
        VarBook usd = o.keptRows() != null ? images.book("book|USD" + tag, heap) : heap.build(HEAP);
        if (currency == null || currency.isBlank() || "USD".equalsIgnoreCase(currency)) {
            return new Built(usd, cut, wfx, o.calc());
        }
        ScenarioFx.Rates rep = wfx.rates(currency).orElse(null);
        if (rep == null) {
            usd.close();
            return null;
        }
        // converted from the USD book's kept rows (as the host's mapped tier converts), kept as its own image
        BookBuild convert = store -> CurrencyBook.convert(usd, rep, new VarBook.Builder(day.date, label, cut, store.apply(cut.size())).clock(clock),
                sums).book();
        VarBook converted = o.keptRows() != null ? images.book("book|" + currency.toUpperCase(java.util.Locale.ROOT) + tag, convert) : convert.build(HEAP);
        usd.close();
        return new Built(converted, cut, wfx, o.calc());
    }

    /**
     * Refuses the date (ENG-3006: the date's inputs are inconsistent, as the host's own loader refuses it) when a vector row belongs to a
     * scenario set that is neither the book's set nor a stress set the date declares: "vectors of the scenario set X beside the date's
     * set Y". The rows of a declared stress set are the stress book's, left out of the normal book (and, in the stress book, the normal
     * set's rows are left out); a row without a set id is {@link #unusable}'s to name.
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

    /** A row of the set, or of no set at all: which set's scenarios its values are of is then unknown ({@link #unusable}). */
    private static boolean ofSet(MarketDay.ScenarioSet set, MarketRows.Row n) {
        String own = n.text("SCENARIO_SET_ID");
        return !com.ash.drishtiplatform.quant.var.VarRows.namesSet(own) || own.equals(set.id());
    }

    /**
     * Why a row cannot be used, or null: it has no key, no trade, no set, no vector or (scenario PVs) no BASE_PV, a vector of another length than
     * the set's dates, or a value that is not a finite number. The words say what the row has and what is needed.
     */
    private static String unusable(MarketDay.ScenarioSet set, MarketRows.Row n, MarketDay.Vectors input, double[] v, int length) {
        String what = input == MarketDay.PV_INPUT ? "scenario PVs" : "scenario P&Ls";
        int need = set.dates().size();
        if (n.key() == null) {
            return "has no " + input.key() + " and every row needs one";
        }
        if (tradeKey(n) == null) {
            return "has no TRADE_ID and no POSITION_ID and every row needs one of them";
        }
        if (!com.ash.drishtiplatform.quant.var.VarRows.namesSet(n.text("SCENARIO_SET_ID"))) {
            return "has no SCENARIO_SET_ID and its " + what + " need one (the date's set is " + set.id() + ")";
        }
        if (length < 0) {
            return "has no " + what + " (" + input.vector() + ") and the scenario set " + set.id() + " needs " + need + ", or the STATUS failed";
        }
        if (FAILED.equalsIgnoreCase(n.text("STATUS"))) {
            return "has the STATUS failed and " + length + " " + what + ": a failed row carries none";
        }
        if (length != need) {
            return "has " + length + " " + what + " and the scenario set " + set.id() + " needs " + need;
        }
        if (input == MarketDay.PV_INPUT && !Double.isFinite(n.number("BASE_PV"))) {
            return (Double.isNaN(n.number("BASE_PV")) ? "has no BASE_PV" : "has the BASE_PV " + n.number("BASE_PV")) + " and its " + what
                    + " need a finite one to give a P&L";
        }
        int j = com.ash.drishtiplatform.quant.var.VarRows.firstNotFinite(v, length);   // the whole vector, inside the window or not
        if (j < 0) {
            return null;
        }
        return "has " + v[j] + " under the scenario " + set.dates().get(j) + " of the set " + set.id() + " and every scenario needs a finite number";
    }

    /** The STATUS of a row its pricer could not value: it carries no vector, and its trade is in no figure, counted ({@link VarBook#failed}). */
    private static final String FAILED = "failed";

    /** Why a row whose currency has no rates on the set cannot be used: its P&amp;L in USD is unknown. */
    private static String noRates(MarketDay.ScenarioSet set, ScenarioFx fx, MarketRows.Row n) {
        String ccy = n.text("CURRENCY");
        if (ccy == null) {
            return "has no CURRENCY and its values on the set " + set.id() + " need one";
        }
        String note = fx.notes().stream().filter(x -> x.regionMatches(true, 0, ccy + ":", 0, ccy.length() + 1)).findFirst().orElse(null);
        return "is in " + ccy + " and the scenario set " + set.id() + " has no rates for it (fx-scenario)" + (note == null ? "" : "; " + note);
    }

    /** A row left out in words, its key first. */
    static String words(VarBook.LeftOut r) {
        return (r.row() == null ? "a row of " + r.input() : r.row()) + ": the trade " + r.trade() + " " + r.why();
    }

    /** The most rows a date may leave out: a date with more of them is not a run with a few bad rows, and is refused. */
    static final int MOST_LEFT_OUT = 100_000;

    private static EngineException inconsistent(LocalDate date, String set, String words) {
        return new EngineException("ENG-3006", Kind.REFUSED, "the inputs of " + date + " are inconsistent: " + words,
                Map.of("date", String.valueOf(date), "date-set", set), null);
    }

    /**
     * Refuses the date when a trade of the set comes twice, over every row of both inputs whoever asks (the failed and the unusable ones count:
     * a trade is sent once), before a vector is read; the first one that comes again is named.
     */
    private static void distinct(MarketDay day, MarketDay.ScenarioSet set, java.util.Collection<MarketRows> inputs, PositionRules rules, boolean matured)
            throws EngineException {
        java.util.Set<String> seen = new java.util.HashSet<>(inputs.stream().mapToInt(MarketRows::size).sum() * 4 / 3 + 1);
        for (MarketRows r : inputs) {
            String[] sets = r.texts("SCENARIO_SET_ID");
            String[] trades = r.texts("TRADE_ID");
            String[] positions = r.texts("POSITION_ID");
            String[] statuses = r.texts("TRADE_STATUS");
            String[] maturities = r.texts("MATURITY_DATE");
            for (int i = 0; i < r.size(); i++) {
                String id = trades != null && trades[i] != null ? trades[i] : positions == null ? null : positions[i];
                if (id != null && (sets == null || sets[i] == null || sets[i].equals(set.id()))
                        && kept(statuses == null ? null : statuses[i], maturities == null ? null : maturities[i], rules, day.date, matured) && !seen.add(id)) {
                    throw MarketRunChecks.twice(day.date, id);
                }
            }
        }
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
        return kept(n.text("TRADE_STATUS"), n.text("MATURITY_DATE"), rules, date, matured);
    }

    private static boolean kept(String status, String maturity, PositionRules rules, LocalDate date, boolean matured) {
        boolean past = pastMaturity(maturity, date);
        return matured ? rules.live(status) && past || "MATURED".equalsIgnoreCase(status) : rules.live(status) && !past;
    }

    /** A maturity (its first 10 characters an ISO date) before the date; a missing or unreadable one is not. */
    static boolean pastMaturity(String maturity, LocalDate date) {
        if (maturity == null || maturity.length() < 10) {
            return false;
        }
        int y = digits(maturity, 0, 4);
        int m = digits(maturity, 5, 7);
        int d = digits(maturity, 8, 10);
        if (y >= 0 && m >= 1 && m <= 12 && d >= 1 && d <= 28 && maturity.charAt(4) == '-' && maturity.charAt(7) == '-' && date.getYear() >= 0) {
            return y * 372L + m * 31L + d < date.getYear() * 372L + date.getMonthValue() * 31L + date.getDayOfMonth();   // a day of every month: no parsing
        }
        try {
            return LocalDate.parse(maturity.substring(0, 10)).isBefore(date);
        } catch (java.time.format.DateTimeParseException e) {
            return false;
        }
    }

    /** The number the digits of {@code s[from..to)} write, -1 when one is no digit. */
    private static int digits(String s, int from, int to) {
        int n = 0;
        for (int i = from; i < to; i++) {
            char c = s.charAt(i);
            if (c < '0' || c > '9') {
                return -1;
            }
            n = n * 10 + c - '0';
        }
        return n;
    }

    private static boolean visible(Filter see, MarketRows.Row n) {
        return see == Filter.ALL || see.test(n::text);
    }

    /**
     * Adds rows exactly as Drishti's loader under its goldens adds them (the position rules, the record's own currency, the newest
     * {@code window} scenarios of each vector): each vector as it is read, with where its row is; the texts and the positions of all of them at
     * the end ({@link #finish}), on the engine's threads.
     */
    private static final class Adder {
        private final VarBook.Builder b;
        private final PositionRules rules;
        private final int window;
        private final double[] scratch;
        /** The matured records' book: each vector kept as float32 (VarMaturedItems), one that cannot be used left out rather than refused. */
        private final boolean matured;
        private final LocalDate date;
        private final ParallelSums sums;
        /** The inputs read, in order: where the arrivals of each begin, its rows, and whether they are scenario PVs. */
        private final List<Part> parts = new ArrayList<>();
        /** The rows that came, in order: each one's place in its input (of a failed one: {@code -1 - place}), and its PV in USD. */
        private int[] place = new int[1_024];
        private double[] pv = new double[1_024];
        private int arrived;
        private int failed;
        private final List<VarBook.LeftOut> left = new ArrayList<>();

        private record Part(int from, MarketRows rows, boolean scenarioPvs) {}

        Adder(VarBook.Builder b, PositionRules rules, int window, boolean matured, LocalDate date, ParallelSums sums) {
            this.matured = matured;
            this.date = date;
            this.b = b;
            this.rules = rules;
            this.window = window;
            this.sums = sums;
            this.scratch = new double[window];
        }

        /** The rows after this are of {@code rows}. */
        void from(MarketRows rows, boolean scenarioPvs) {
            parts.add(new Part(arrived, rows, scenarioPvs));
        }

        private void came(int at, double pvUsd) {
            if (arrived == place.length) {
                place = Arrays.copyOf(place, arrived * 2);
                pv = Arrays.copyOf(pv, arrived * 2);
            }
            place[arrived] = at;
            pv[arrived++] = pvUsd;
        }

        /** True when the pricer says the row failed (no vector): its trade is counted and in no figure (of the matured records: left out). */
        boolean failed(MarketRows.Row n, int length) {
            if (length >= 0 || !FAILED.equalsIgnoreCase(n.text("STATUS"))) {
                return false;
            }
            if (!matured) {
                came(-1 - n.row(), Double.NaN);
                failed++;
            }
            return true;
        }

        /** One row: {@code v[0..length)} its vector (read now, not kept) and its PV in USD. */
        void row(MarketRows.Row n, double[] v, int length, double pvUsd) {
            System.arraycopy(v, length - window, scratch, 0, window);  // the newest window scenarios; the builder copies the row
            if (matured) {
                for (int j = 0; j < window; j++) {
                    scratch[j] = (float) scratch[j];                    // as VarMaturedItems keeps a matured record's vector
                }
            }
            b.vector(scratch, window);
            came(n.row(), pvUsd);
        }

        private Part part(int arrival) {
            int k = parts.size() - 1;
            while (parts.get(k).from > arrival) {
                k--;
            }
            return parts.get(k);
        }

        /** Whether a row can be used; one that cannot is left out ({@link #leave}). */
        boolean usable(MarketDay day, MarketDay.ScenarioSet set, MarketRows.Row n, MarketDay.Vectors input, double[] v, int length) throws EngineException {
            String why = unusable(set, n, input, v, length);
            if (why != null) {
                leave(input, n, why);
            }
            return why == null;
        }

        /** Leaves a row out: in no figure, counted and named with its reason. Of the matured records: left out without a word, as in-tree. */
        void leave(MarketDay.Vectors input, MarketRows.Row n, String why) throws EngineException {
            if (matured) {
                return;
            }
            if (left.size() == MOST_LEFT_OUT) {
                throw inconsistent(date, String.valueOf(n.text("SCENARIO_SET_ID")), "more than " + MOST_LEFT_OUT + " rows cannot be used, the first: "
                        + words(left.get(0)));
            }
            left.add(new VarBook.LeftOut(input.name(), n.key(), tradeKey(n), why));
        }

        /** Every row's ids and attributes, once all vectors are there. */
        void finish(MarketDay.ScenarioSet set) throws EngineException {
            left.sort(java.util.Comparator.comparing((VarBook.LeftOut r) -> String.valueOf(r.row())).thenComparing(r -> String.valueOf(r.trade())));
            if (!left.isEmpty() && arrived == failed) {               // no row of the book: nothing to answer from
                throw inconsistent(date, set.id(), "none of its rows can be used, " + left.size() + " left out, the first: " + words(left.get(0)));
            }
            b.leftOut(left);
            int[] kept = new int[arrived - failed];                      // the rows of the book, by arrival
            for (int i = 0, k = 0; i < arrived; i++) {
                if (place[i] >= 0) {
                    kept[k++] = i;
                }
            }
            b.failedRows(failed);
            List<String> cols = b.textColumns();
            int n = kept.length;
            String[] ids = new String[n];
            String[][] own = new String[cols.size()][];                  // the texts that are not a column of the input as it is
            for (String c : List.of("POSITION_ID", "POSITION_RULE", "INSTRUMENT_ID", "SECURITY_ID", "CURRENCY", CurrencyTotals.COLUMN)) {
                own[cols.indexOf(c)] = new String[n];
            }
            String[] position = own[cols.indexOf("POSITION_ID")];
            String[] rule = own[cols.indexOf("POSITION_RULE")];
            String[] instrument = own[cols.indexOf("INSTRUMENT_ID")];
            String[] security = own[cols.indexOf("SECURITY_ID")];
            String[] currency = own[cols.indexOf("CURRENCY")];
            String[] pvCurrency = own[cols.indexOf(CurrencyTotals.COLUMN)];
            sums.ranges(n, 4_096, (from, to) -> {
                for (int k = from; k < to; k++) {
                    Part p = part(kept[k]);
                    MarketRows r = p.rows;
                    int at = place[kept[k]];
                    String trade = r.text("TRADE_ID", at);
                    String sec = r.text("SECURITY_ID", at);
                    if (trade == null) {
                        trade = r.text("POSITION_ID", at);              // a position sent whole: never derived
                        position[k] = trade;
                        rule[k] = VarBook.SUPPLIED;
                        instrument[k] = sec != null ? sec : trade;
                        security[k] = sec;
                    } else {
                        PositionRules.Derived d = rules.derive(trade, r.text("TT_BOOK", at), r.text("PRODUCT_GROUP", at), r.text("PRODUCT_TYPE", at),
                                c -> r.text(c, at));
                        position[k] = d.positionId();
                        rule[k] = d.rule();
                        instrument[k] = d.instrumentId();
                        security[k] = d.securityId();
                    }
                    ids[k] = trade;
                    String stated = r.text("TRADE_CURRENCY", at);
                    currency[k] = stated != null ? stated : r.text("CURRENCY", at);
                    pvCurrency[k] = p.scenarioPvs ? r.text("CURRENCY", at) : null;
                }
            });
            // each column's arrays found once per input; the rows then read them by place
            String[][][] in = new String[cols.size()][parts.size()][];
            double[][] quantity = new double[parts.size()][];
            for (int p = 0; p < parts.size(); p++) {
                for (int c = 0; c < cols.size(); c++) {
                    in[c][p] = own[c] != null ? null : parts.get(p).rows.texts(cols.get(c));
                }
                quantity[p] = parts.get(p).rows.numbers("QUANTITY");
            }
            int second = parts.size() > 1 ? parts.get(1).from : Integer.MAX_VALUE;    // two inputs at most: scenario PVs, P&L vectors
            b.attributes(ids, (c, k) -> {
                if (own[c] != null) {
                    return own[c][k];
                }
                String[] a = in[c][kept[k] >= second ? 1 : 0];
                return a == null ? null : a[place[kept[k]]];
            }, (c, k) -> {
                if (c == 1) {
                    return pv[kept[k]];
                }
                double[] q = quantity[kept[k] >= second ? 1 : 0];
                return q == null ? Double.NaN : q[place[kept[k]]];
            }, sums);
        }
    }
}
