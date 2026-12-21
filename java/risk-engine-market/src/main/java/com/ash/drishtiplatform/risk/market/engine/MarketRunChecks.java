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
import com.ash.drishtiplatform.api.engine.Batch;
import com.ash.drishtiplatform.api.engine.Scan;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;

/**
 * Whether the rows of a date's vector inputs are one run this engine can answer: the checks that need a record's own words (RUN_KIND,
 * BATCH_ID, VALUE_TYPE, GRAIN, SOURCE_SYSTEM, TRADE_IDS, the valuation dates). A date that fails one is refused by a code of its own
 * (RSK-3170 to RSK-3174; RSK-3175: {@link #twice}), never answered from some of its rows, and the host answers it by its own route.
 *
 * <p>The checks are made on every row of both inputs, whatever the trade's status or what the viewer may read, in the pass over the plain
 * columns ({@link MarketRows#read}), before the first vector is read. Runs, forms and covered trades are counted per scenario set: a
 * stress set may come from a run of its own. A column the table does not keep is not checked, and a blank is never a contradiction: only
 * what a record says can refuse its date (a table or a sender older than the columns says nothing and is answered as before). An
 * intraday row wins over every other finding, then the lowest code; the row named is the one with the smallest key, so the words do not
 * depend on the order of delivery. Nothing is kept per row.
 */
final class MarketRunChecks {

    static final String INTRADAY = "RSK-3170";
    static final String RUNS = "RSK-3171";
    static final String VALUED = "RSK-3172";
    static final String COVERED = "RSK-3173";
    static final String RECORD = "RSK-3174";
    static final String TWICE = "RSK-3175";
    /** Two normal, or two stress, scenario sets on the date ({@link MarketDay#usable(MarketDay.ScenarioSet, boolean)}). */
    static final String SETS = "RSK-3176";
    /** A set without days, or with days out of order. */
    static final String DAYS = "RSK-3177";
    /**
     * The codes that refuse a date for what its rows are: the session remembers the refusal, so no later ask reads them again. A refusal of
     * the sets (RSK-3176, RSK-3177) reads nothing and belongs to the set asked: two stress sets refuse the stressed figures alone.
     */
    static final Set<String> CODES = Set.of(INTRADAY, RUNS, VALUED, COVERED, RECORD, TWICE);

    private static final String TRADE_IDS = "TRADE_IDS";
    /** The columns read for the checks alone: tested by batch, never kept with the rows; TRADE_IDS in a pass of its own ({@link #covered}). */
    static final Set<String> COLUMNS = Set.of("RUN_KIND", "BATCH_ID", "VALUE_TYPE", "GRAIN", "SOURCE_SYSTEM", TRADE_IDS, "VALUATION_DATE",
            "BASE_VALUATION_DATE");
    /** The most BATCH_IDs a set's count holds: more are said as "more than". */
    private static final int BATCHES = 100;

    private record Finding(String input, String key, String words) {}

    /** What the rows of one scenario set say together. */
    private static final class SetRun {
        final TreeSet<String> batches = new TreeSet<>();
        boolean moreBatches;
        final Map<String, TreeSet<String>> pairs = new TreeMap<>();
        boolean trades;
        boolean positions;
        // the last row's own texts: rows of one run repeat them, so the sets are asked only when one changes
        String batch;
        String system;
        String type;
        String grain;
    }

    private final LocalDate date;
    private final Map<String, Finding> found = new HashMap<>();
    private final Map<String, SetRun> sets = new TreeMap<>();
    private String lastSet;
    private SetRun last;

    MarketRunChecks(LocalDate date) {
        this.date = date;
    }

    /** The columns of {@code t} the row pass reads for the checks alone. */
    static Set<String> of(InputTable t) {
        Set<String> out = new TreeSet<>(COLUMNS);
        out.retainAll(t.columns());
        out.remove(TRADE_IDS);
        return out;
    }

    /** A column of a batch; a blank text is null, and every text of a column the table does not keep. */
    private record Texts(Batch batch, String column, String[] values) {
        static Texts of(Batch b, Set<String> kept, String column) {
            return new Texts(b, column, kept.contains(column) ? b.texts(column) : null);
        }

        boolean kept() {
            return values != null;
        }

        String at(int i) {
            return values == null || batch.isNull(column, i) || values[i] == null || values[i].isBlank() ? null : values[i];
        }
    }

    /** One record's own words. */
    private record Says(String type, String grain, String system, String trade, String position) {}

    /** Tests a batch of {@code input}'s rows, read with the columns {@code read}. */
    void batch(MarketDay.Vectors input, Set<String> read, Batch b) {
        Texts kinds = Texts.of(b, read, "RUN_KIND");
        Texts batches = Texts.of(b, read, "BATCH_ID");
        Texts types = Texts.of(b, read, "VALUE_TYPE");
        Texts grains = Texts.of(b, read, "GRAIN");
        Texts systems = Texts.of(b, read, "SOURCE_SYSTEM");
        Texts valued = Texts.of(b, read, "VALUATION_DATE");
        Texts based = Texts.of(b, read, "BASE_VALUATION_DATE");
        Texts keys = Texts.of(b, read, input.key());
        Texts setIds = Texts.of(b, read, "SCENARIO_SET_ID");
        Texts trades = Texts.of(b, read, "TRADE_ID");
        Texts positions = Texts.of(b, read, "POSITION_ID");
        String form = input == MarketDay.PV_INPUT ? "PV" : "PNL";
        for (int i = 0; i < b.rows(); i++) {
            String kind = kinds.at(i);
            String batch = batches.at(i);
            if (kind != null && kind.strip().equalsIgnoreCase("INTRADAY")) {
                note(INTRADAY, input, keys.at(i), batch == null ? "" : ", batch " + batch);
                continue;                                               // an update, not a row of the run
            }
            SetRun s = set(setIds.at(i));
            if (batch != null && !batch.equals(s.batch)) {
                s.batch = batch;
                s.batches.add(batch);
                if (s.batches.size() > BATCHES) {
                    s.batches.pollLast();
                    s.moreBatches = true;
                }
            }
            String dated = dated(valued.at(i), based.at(i));
            if (dated != null) {
                note(VALUED, input, keys.at(i), dated);
            }
            Says w = new Says(types.at(i), grains.at(i), systems.at(i), trades.at(i), positions.at(i));
            boolean supplied = w.grain == null ? w.trade == null : w.grain.strip().equalsIgnoreCase("POSITION");
            s.positions |= supplied;
            s.trades |= !supplied;
            String why = contradicts(form, w, trades.kept(), positions.kept());
            if (why != null) {
                note(RECORD, input, keys.at(i), why);
            } else if (w.system != null && w.type != null && w.grain != null
                    && !(w.system.equals(s.system) && w.type.equals(s.type) && w.grain.equals(s.grain))) {
                s.system = w.system;
                s.type = w.type;
                s.grain = w.grain;
                s.pairs.computeIfAbsent(w.system.strip(), x -> new TreeSet<>()).add(upper(w.type) + "/" + upper(w.grain));
            }
        }
    }

    /** What is wrong with the dates a row's PVs are valued on (its first 10 characters read); null when nothing. A value that does not
     *  start as a date is written (yyyy-mm-dd: a store's number of days, say) is not checked. */
    private String dated(String valued, String based) {
        String v = day(valued);
        String b = day(based);
        if (v == null && b == null) {
            return null;
        }
        if (v != null && b != null && !v.equals(b)) {
            return "the scenario PVs are valued on " + v + " and the base PV on " + b + ": one run values both on one date";
        }
        String on = v != null ? v : b;
        return on.equals(date.toString()) ? null : "the PVs are valued on " + on + ", not on the business date " + date;
    }

    /** Where a record's words disagree with its input or its ids, in the words of the host's loader; null when nowhere. */
    private static String contradicts(String form, Says w, boolean tradesKept, boolean positionsKept) {
        if (w.type != null && !w.type.strip().equalsIgnoreCase(form)) {
            String t = upper(w.type);
            return !t.equals("PV") && !t.equals("PNL") ? "VALUE_TYPE " + w.type + " is not PV or PNL"
                    : "VALUE_TYPE " + t + " but the record is " + (form.equals("PV") ? "scenario PVs" : "a P&L vector");
        }
        if (w.grain == null) {
            return null;
        }
        String g = w.grain.strip();
        if (g.equalsIgnoreCase("TRADE")) {
            return tradesKept && w.trade == null ? "GRAIN TRADE without a TRADE_ID"
                    : w.position != null ? "GRAIN TRADE with a POSITION_ID " + w.position + " (a trade's position is derived by the rules)" : null;
        }
        if (g.equalsIgnoreCase("POSITION")) {
            return positionsKept && w.position == null ? "GRAIN POSITION without a POSITION_ID"
                    : w.trade != null ? "GRAIN POSITION with a TRADE_ID " + w.trade + " (a supplied position names its trades in TRADE_IDS)" : null;
        }
        return "GRAIN " + w.grain + " is not TRADE or POSITION";
    }

    private SetRun set(String id) {
        if (last == null || !Objects.equals(id, lastSet)) {
            last = sets.computeIfAbsent(id == null ? "" : id, x -> new SetRun());
            lastSet = id;
        }
        return last;
    }

    private static String upper(String s) {
        return s.strip().toUpperCase(Locale.ROOT);
    }

    /** The day a text starts with; null when it does not start with one. */
    private static String day(String s) {
        if (s == null || s.length() < 10 || s.charAt(4) != '-' || s.charAt(7) != '-') {
            return null;
        }
        for (int i = 0; i < 10; i++) {
            if (i != 4 && i != 7 && (s.charAt(i) < '0' || s.charAt(i) > '9')) {
                return null;
            }
        }
        return s.length() == 10 ? s : s.substring(0, 10);
    }

    /** Keeps the finding of a code whose row has the smallest key. */
    private void note(String code, MarketDay.Vectors input, String key, String words) {
        Finding have = found.get(code);
        if (have == null || order(input.name(), key, words).compareTo(order(have.input, have.key, have.words)) < 0) {
            found.put(code, new Finding(input.name(), key, words));
        }
    }

    private static String order(String input, String key, String words) {
        return (key == null ? "" : key) + '\0' + input + '\0' + words;
    }

    /** Refuses the date when its rows say so: called once both inputs' plain columns are read, before any vector is. */
    void verify(MarketDay day, Map<MarketDay.Vectors, MarketRows> rows, Control control) throws EngineException {
        Finding f = found.get(INTRADAY);
        if (f != null) {
            throw refusal(INTRADAY, f, date + " has intraday updates (" + row(f) + f.words + "): this engine answers the morning run alone and does not "
                    + "apply updates");
        }
        for (Map.Entry<String, SetRun> e : sets.entrySet()) {
            SetRun s = e.getValue();
            if (s.batches.size() > 1) {
                throw new EngineException(RUNS, Kind.REFUSED, "the vectors of " + date + " come from " + (s.moreBatches ? "more than " : "") + s.batches.size()
                        + " runs (BATCH_ID " + String.join(", ", s.batches.stream().limit(5).toList()) + (s.batches.size() > 5 ? ", ..." : "")
                        + "): one run per date", Map.of("date", date.toString(), "scenario-set", e.getKey()), null);
            }
        }
        f = found.get(VALUED);
        if (f != null) {
            throw refusal(VALUED, f, row(f) + ": " + f.words);
        }
        if (sets.values().stream().anyMatch(s -> s.positions && s.trades)) {
            covered(day, rows, control);
        }
        f = found.get(RECORD);
        if (f != null) {
            throw refusal(RECORD, f, row(f) + ": " + f.words);
        }
        for (Map.Entry<String, SetRun> e : sets.entrySet()) {
            for (Map.Entry<String, TreeSet<String>> p : e.getValue().pairs.entrySet()) {
                if (p.getValue().size() > 1) {
                    throw new EngineException(RECORD, Kind.REFUSED, p.getKey() + " sends " + String.join(" and ", p.getValue()) + " on " + date
                            + ": one source system sends one form and one grain on one date", Map.of("date", date.toString(), "scenario-set", e.getKey()), null);
                }
            }
        }
    }

    /**
     * Refuses a date on which a supplied position names, in TRADE_IDS, a trade the same scenario set also holds on its own. TRADE_IDS is
     * read here and nowhere else, and only when a set has both positions and trades: a date of positions alone, or of trades alone, reads
     * nothing. The trade ids are the ones the rows already hold.
     */
    private void covered(MarketDay day, Map<MarketDay.Vectors, MarketRows> rows, Control control) throws EngineException {
        if (rows.keySet().stream().noneMatch(v -> day.vectors(v).columns().contains(TRADE_IDS))) {
            return;
        }
        Map<String, Set<String>> trades = new HashMap<>();
        for (MarketRows r : rows.values()) {
            for (int i = 0; i < r.size(); i++) {
                String t = r.text("TRADE_ID", i);
                if (t != null) {
                    trades.computeIfAbsent(Objects.requireNonNullElse(r.text("SCENARIO_SET_ID", i), ""), x -> new HashSet<>()).add(t);
                }
            }
        }
        for (MarketDay.Vectors v : rows.keySet()) {
            InputTable t = day.vectors(v);
            if (!t.columns().containsAll(Set.of(TRADE_IDS, "POSITION_ID"))) {
                continue;
            }
            Set<String> cols = Set.of(v.key(), "POSITION_ID", "SCENARIO_SET_ID", TRADE_IDS);
            t.scan(new Scan(List.copyOf(cols), Filter.ALL, 65_536), b -> {
                control.check();
                Texts keys = Texts.of(b, cols, v.key());
                Texts positions = Texts.of(b, cols, "POSITION_ID");
                Texts setIds = Texts.of(b, cols, "SCENARIO_SET_ID");
                Texts names = Texts.of(b, cols, TRADE_IDS);
                for (int i = 0; i < b.rows(); i++) {
                    String ids = names.at(i);
                    if (ids == null || positions.at(i) == null) {
                        continue;
                    }
                    Set<String> sent = trades.getOrDefault(Objects.requireNonNullElse(setIds.at(i), ""), Set.of());
                    for (String x : ids.replaceAll("[\\[\\]\"]", "").split(",")) {
                        if (sent.contains(x.strip())) {
                            note(COVERED, v, keys.at(i), "the supplied position " + positions.at(i) + " covers the trade " + x.strip()
                                    + ", which is also sent on its own: it would count twice");
                        }
                    }
                }
            });
        }
        Finding f = found.get(COVERED);
        if (f != null) {
            throw refusal(COVERED, f, f.words);
        }
    }

    /** Each refusal of a date in the words for a viewer who does not see every row: the cause alone, no row, trade, run, date or count. */
    private static final Map<String, String> CAUSES = Map.of(INTRADAY, "it has intraday updates", RUNS, "its rows come from more than one run", VALUED,
            "some PVs are not valued on the business date", COVERED, "a supplied position covers a trade that is also sent on its own", RECORD,
            "its records contradict themselves, or one source system sends two forms", TWICE, "a trade is sent twice", "ENG-3006",
            "it holds rows that cannot be used, or rows of another scenario set");

    /** {@code e} for a viewer who does not see every row: the refusal of what the date's rows are, naming none of them; anything else as it is. */
    static EngineException unnamed(EngineException e, LocalDate date) {
        String cause = CAUSES.get(e.code());
        return cause == null ? e : new EngineException(e.code(), e.kind(), "no figure of " + date + ": " + cause, Map.of("date", date.toString()), null);
    }

    /** The refusal of a date that holds the trade {@code id} a second time. */
    static EngineException twice(LocalDate date, String id) {
        return new EngineException(TWICE, Kind.REFUSED, "the vectors of " + date + " hold the trade " + id + " twice",
                Map.of("date", date.toString(), "trade", id), null);
    }

    private static String row(Finding f) {
        return f.key == null ? "a row of " + f.input + " without its key" : f.key;
    }

    private EngineException refusal(String code, Finding f, String words) {
        return new EngineException(code, Kind.REFUSED, words, f.key == null ? Map.of("date", date.toString(), "input", f.input)
                : Map.of("date", date.toString(), "input", f.input, "row", f.key), null);
    }
}
