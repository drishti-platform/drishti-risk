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
package com.ash.drishtiplatform.risk.ccr.engine;

import com.ash.drishtiplatform.api.engine.Batch;
import com.ash.drishtiplatform.api.engine.Control;
import com.ash.drishtiplatform.api.engine.EngineException;
import com.ash.drishtiplatform.api.engine.Filter;
import com.ash.drishtiplatform.api.engine.InputTable;
import com.ash.drishtiplatform.api.engine.Inputs;
import com.ash.drishtiplatform.api.engine.MemoryBudget;
import com.ash.drishtiplatform.api.engine.Missing;
import com.ash.drishtiplatform.api.engine.Scan;
import com.ash.drishtiplatform.api.engine.Snapshot;
import com.ash.drishtiplatform.api.engine.VectorScan;
import com.ash.drishtiplatform.quant.exposure.CsaTerms;
import com.ash.drishtiplatform.risk.ccr.calc.ExposureBook;
import com.ash.drishtiplatform.quant.exposure.ExposureGrid;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;

/**
 * One business date's CCR inputs in a canonical order (paths sorted by trade and grid index; every other input by its key), and the
 * exposure book built from them per visibility, by Drishti's own builder. Netting sets without a CSA are unmargined; a balance's
 * holdings are its NET (posted negative), as the loader reads a balance without positions.
 *
 * <p>The paths are read at the first output that needs them (a session that finds its book in the host's kept image reads none to answer a
 * scope), in one pass each: the columns by batch into one array a column, each delivered vector copied once from the host's buffer into its
 * row; no map a row, no second copy. They are the session's one copy of the trades' paths (a set cut by a scope, a trade's share and a
 * what-if copy read them by trade through an index built once), counted in the session's memory. The limits are read at
 * the first output that needs them ({@link CcrExtras}).
 *
 * <p>Runs (i9a, X1): the date may hold several simulation runs; a path row belongs to the run its {@code RUN_ID} names (a row without one,
 * to every run). The date's run is its newest complete one (by {@code COMPUTED_AT}; {@code STATUS} absent counts as complete; among equals
 * the first by {@code RUN_ID}), as Drishti's loader chooses it; any other is asked by name.
 */
final class CcrDay {

    static final String RUN = "simulation-run";
    static final String PATH = "exposure-path";
    static final String SET = "netting-set";
    static final String CSA = "csa";
    static final String BALANCE = "collateral-balance";
    static final String VALUATION = "trade-valuation";
    static final String SET_TRADE = "netting-set-trade";
    static final Map<String, String> CONTRACT = Map.of(RUN, "risk/simulation-run@1", PATH, "risk/exposure-path@1", SET, "risk/netting-set@1",
            CSA, "risk/csa@1", BALANCE, "risk/collateral-balance@1", VALUATION, "risk/trade-valuation@1",
            SET_TRADE, "risk/netting-set-trade@1");
    private static final Set<String> NUMBERS = Set.of("PATHS", "GRID_INDEX", "NOTIONAL", "THRESHOLD_THEM", "THRESHOLD_US", "MTA", "MTA_THEM",
            "MTA_US", "INDEPENDENT_AMOUNT", "ROUNDING", "MPOR_DAYS", "MARGIN_FREQUENCY_DAYS", "NET", "IM_HELD", "MTM");
    /** The run statuses a date's run is chosen among (absent: complete). */
    private static final String COMPLETE = "complete";
    private static final Map<String, List<String>> NEEDED = Map.of(RUN, List.of("RUN_ID", "PATHS", "GRID_DATES"),
            PATH, List.of("TRADE_ID", "GRID_INDEX", "MTM"), SET, List.of("NETTING_SET_ID"), CSA, List.of("CSA_ID"), BALANCE, List.of("BALANCE_ID"),
            VALUATION, List.of("TRADE_ID", "MTM"), SET_TRADE, List.of("NETTING_SET_ID", "TRADE_ID", "MTM"));

    final Snapshot snapshot;
    final LocalDate date;
    /** The date's run (its newest complete one), or null. */
    final Map<String, Object> run;
    /** Every run of the date by its id. */
    final Map<String, Map<String, Object>> runs;
    final Map<String, Map<String, Object>> sets;
    final Map<String, Map<String, Object>> csas;
    final Map<String, Map<String, Object>> balances;
    final Map<String, Double> mtm0;
    private final Map<String, Missing> missing;
    private final Inputs inputs;
    private final long bytes;
    /** The path input and the columns read of it (null when the date has no usable paths). */
    private final InputTable pathTable;
    private final List<String> pathColumns;
    private volatile PathRows paths;
    private final Map<String, ExposureGrid> grids = new java.util.concurrent.ConcurrentHashMap<>();
    private final Map<String, List<String>> runFlags = new java.util.concurrent.ConcurrentHashMap<>();
    private volatile CcrExtras.Limits limits;

    private CcrDay(Snapshot snapshot, Inputs inputs, Map<String, Object> run, Map<String, Map<String, Object>> runs, InputTable pathTable,
            List<String> pathColumns, Map<String, Map<String, Object>> sets, Map<String, Map<String, Object>> csas,
            Map<String, Map<String, Object>> balances, Map<String, Double> mtm0, Map<String, Missing> missing) {
        this.snapshot = snapshot;
        this.inputs = inputs;
        this.date = LocalDate.parse(snapshot.dimensions().get("date"));
        this.run = run;
        this.runs = runs;
        this.pathTable = pathTable;
        this.pathColumns = pathColumns;
        this.sets = sets;
        this.csas = csas;
        this.balances = balances;
        this.mtm0 = mtm0;
        this.missing = missing;
        this.bytes = 256L * (runs.size() + sets.size() + csas.size() + balances.size() + mtm0.size());
    }

    static CcrDay read(Snapshot snapshot, Inputs inputs, Control control) throws EngineException {
        Map<String, Missing> missing = new TreeMap<>();
        Map<String, List<Map<String, Object>>> rows = new HashMap<>();
        InputTable pathTable = null;
        List<String> pathColumns = List.of();
        for (String name : List.of(RUN, PATH, SET, CSA, BALANCE, VALUATION, SET_TRADE)) {
            if (SET_TRADE.equals(name) && !rows.get(VALUATION).isEmpty()) {
                rows.put(name, List.of());                              // the valuations name today's MtM: the stored members are not read
                continue;
            }
            InputTable t = inputs.table(name);
            if (!t.present()) {
                missing.put(name, new Missing(name, CONTRACT.get(name), snapshot, List.of(), List.of()));
                rows.put(name, List.of());
                continue;
            }
            List<String> lacking = NEEDED.get(name).stream().filter(c -> !t.columns().contains(c)).toList();
            if (!lacking.isEmpty()) {
                missing.put(name, new Missing(name, CONTRACT.get(name), snapshot, lacking, List.of()));
                rows.put(name, List.of());
                continue;
            }
            List<String> cols = t.columns().stream().filter(c -> !(PATH.equals(name) && "MTM".equals(c))).sorted().toList();
            if (PATH.equals(name)) {
                pathTable = t;                                          // read at the first output that needs the rows
                pathColumns = cols;
                continue;
            }
            List<Map<String, Object>> out = new ArrayList<>();
            t.scan(new Scan(cols, Filter.ALL, 4_096), b -> {
                control.check();
                for (int i = 0; i < b.rows(); i++) {
                    out.add(row(b, cols, i));
                }
            });
            rows.put(name, out);
        }
        Map<String, Map<String, Object>> runs = byKey(rows.get(RUN), "RUN_ID");
        Map<String, Double> mtm0 = new TreeMap<>();
        rows.get(VALUATION).forEach(r -> mtm0.put(String.valueOf(r.get("TRADE_ID")), num(r, "MTM")));
        if (mtm0.isEmpty()) {                                           // a date without trade valuations: the sets' stored members and MtM (Drishti's loader)
            rows.get(SET_TRADE).forEach(r -> {
                double m = num(r, "MTM");
                if (text(r, "TRADE_ID") != null && !Double.isNaN(m)) {
                    mtm0.put(text(r, "TRADE_ID"), m);
                }
            });
        }
        return new CcrDay(snapshot, inputs, newestComplete(runs), Map.copyOf(runs), pathTable, pathColumns, byKey(rows.get(SET), "NETTING_SET_ID"),
                byKey(rows.get(CSA), "CSA_ID"), byKey(rows.get(BALANCE), "BALANCE_ID"), mtm0, missing);
    }

    /**
     * The date's run as Drishti's loader chooses it: the newest complete one by {@code COMPUTED_AT} ({@code STATUS} absent counts as
     * complete), the first by {@code RUN_ID} among equals; null when none is complete.
     */
    static Map<String, Object> newestComplete(Map<String, Map<String, Object>> runs) {
        Map<String, Object> best = null;
        for (Map<String, Object> r : runs.values()) {                   // by RUN_ID
            String status = text(r, "STATUS");
            if (status != null && !status.equalsIgnoreCase(COMPLETE)) {
                continue;
            }
            if (best == null || String.valueOf(text(r, "COMPUTED_AT")).compareTo(String.valueOf(text(best, "COMPUTED_AT"))) > 0) {
                best = r;
            }
        }
        return best;
    }

    /** The run asked by name ({@code run}; empty: the date's run), or null when the date holds no run of that name. */
    Map<String, Object> run(String name) {
        return name == null || name.isBlank() ? run : runs.get(name.strip());
    }

    /** The host's memory budget (the session's): the path rows are reserved on it while they are read, null in a unit test of the day alone. */
    private volatile MemoryBudget budget;

    void budget(MemoryBudget b) {
        this.budget = b;
    }

    /** The bytes of path rows the day holds a reservation for (the book's own reservation does not count them again). */
    long heldPathBytes() {
        PathRows p = paths;
        return p == null || p.hold == null ? 0 : p.bytes();
    }

    /** The date's path rows, read at the first output that needs them (every run's; empty when the date has none). */
    PathRows paths(Control control) throws EngineException {
        PathRows p = paths;
        if (p == null) {
            synchronized (this) {
                p = paths;
                if (p == null) {
                    p = pathTable == null ? PathRows.EMPTY : PathRows.read(pathTable, pathColumns, control, budget);
                    paths = p;
                }
            }
        }
        return p;
    }

    /**
     * Lets go of the path rows (heap review item 3): a book in the host's kept image reads none, and a cut-set ask reads them again at its
     * first need. Answers the bytes they held. A reader already holding them keeps its copy.
     */
    long dropPaths() {
        synchronized (this) {
            PathRows p = paths;
            if (p == null || p == PathRows.EMPTY) {
                return 0;
            }
            paths = null;
            if (p.hold != null) {
                p.hold.close();
            }
            return p.bytes();
        }
    }

    /** The path rows read so far (0 before the first output that needs them). */
    int pathRowsRead() {
        PathRows p = paths;
        return p == null ? 0 : p.size();
    }

    /** True when path row {@code i} is of the run {@code runId} (a row that names no run is of every run). */
    private static boolean ofRun(PathRows r, int i, String runId) {
        String x = r.text("RUN_ID", i);
        return x == null || x.equals(runId);
    }

    /**
     * What is not consistent about a run, in the words Drishti's exposure flags use: {@code run-not-complete} (its STATUS is another than
     * complete), {@code run-currency} (its CURRENCY is not USD: paths are in USD), {@code run-batch} (a path row of the run names another
     * BATCH_ID than the run's). Empty: consistent. Read once a run.
     */
    List<String> runFlags(Map<String, Object> runRow, Control control) throws EngineException {
        String id = String.valueOf(text(runRow, "RUN_ID"));
        List<String> have = runFlags.get(id);
        if (have != null) {
            return have;
        }
        List<String> f = new ArrayList<>();
        String status = text(runRow, "STATUS");
        if (status != null && !status.equalsIgnoreCase(COMPLETE)) {
            f.add("run-not-complete");
        }
        String ccy = text(runRow, "CURRENCY");
        if (ccy != null && !ccy.equalsIgnoreCase("USD")) {
            f.add("run-currency");
        }
        String batch = text(runRow, "BATCH_ID");
        if (batch != null) {
            PathRows r = paths(control);
            for (int i = 0; i < r.size(); i++) {
                String b = r.text("BATCH_ID", i);
                if (b != null && ofRun(r, i, id) && !b.equals(batch)) {
                    f.add("run-batch");
                    break;
                }
            }
        }
        List<String> out = List.copyOf(f);
        runFlags.put(id, out);
        return out;
    }

    /** What the date does not have of one input (null when it has it): the limits read at this first question about them. */
    Missing missing(String input, Control control) throws EngineException {
        if (CcrExtras.LIMIT_INPUTS.contains(input)) {
            return limits(control).missing().get(input);
        }
        return missing.get(input);
    }

    /** The credit limits, read at the first output that needs them. */
    CcrExtras.Limits limits(Control control) throws EngineException {
        CcrExtras.Limits l = limits;
        if (l == null) {
            synchronized (this) {
                l = limits;
                if (l == null) {
                    l = CcrExtras.Limits.read(snapshot, inputs, control);
                    limits = l;
                }
            }
        }
        return l;
    }

    private static Map<String, Map<String, Object>> byKey(List<Map<String, Object>> rows, String key) {
        Map<String, Map<String, Object>> m = new TreeMap<>();
        rows.forEach(r -> m.put(String.valueOf(r.get(key)), r));
        return m;
    }

    private static Map<String, Object> row(Batch b, List<String> cols, int i) {
        Map<String, Object> m = new HashMap<>();
        for (String c : cols) {
            if (!b.isNull(c, i)) {
                m.put(c, NUMBERS.contains(c) ? (Object) b.numbers(c)[i] : b.texts(c)[i]);
            }
        }
        return m;
    }

    static double num(Map<String, Object> r, String c) {
        Object v = r == null ? null : r.get(c);
        return v instanceof Number n ? n.doubleValue() : v == null ? Double.NaN : Double.parseDouble(v.toString());
    }

    static String text(Map<String, Object> r, String c) {
        Object v = r == null ? null : r.get(c);
        return v == null || v.toString().isEmpty() ? null : v.toString();
    }

    /**
     * The exposure paths of the date, one row a trade and grid index, sorted by trade and grid index: each column one array (a text column's
     * null cells null; a number column's null cells absent), each row's vector as delivered (null when the row has none).
     */
    static final class PathRows {
        static final PathRows EMPTY = new PathRows(new String[0], new int[0], new double[0][], Map.of(), Map.of(), Map.of());

        final String[] trade;
        final int[] k;
        final double[][] mtm;
        private final Map<String, String[]> texts;
        private final Map<String, double[]> numbers;
        private final Map<String, boolean[]> present;
        /** Each trade's rows: from, to (one past). */
        private final Map<String, int[]> byTrade = new HashMap<>();
        /** What the host's budget holds for these rows (null: none was asked); closed with {@link CcrDay#dropPaths}. */
        MemoryBudget.Reservation hold;

        private PathRows(String[] trade, int[] k, double[][] mtm, Map<String, String[]> texts, Map<String, double[]> numbers, Map<String, boolean[]> present) {
            this.trade = trade;
            this.k = k;
            this.mtm = mtm;
            this.texts = texts;
            this.numbers = numbers;
            this.present = present;
            for (int i = 0; i < trade.length; ) {
                int j = i;
                while (j < trade.length && trade[j].equals(trade[i])) {
                    j++;
                }
                byTrade.put(trade[i], new int[] {i, j});
                i = j;
            }
        }

        int size() {
            return trade.length;
        }

        /** The cell of a column as the row's text: null when absent or empty; a number as {@link Double#toString}. */
        String text(String column, int row) {
            String[] t = texts.get(column);
            if (t != null) {
                return t[row] == null || t[row].isEmpty() ? null : t[row];
            }
            double[] d = numbers.get(column);
            return d == null || !present.get(column)[row] ? null : Double.toString(d[row]);
        }

        /** The cell of a number column; NaN when absent. */
        double number(String column, int row) {
            double[] d = numbers.get(column);
            return d == null || !present.get(column)[row] ? Double.NaN : d[row];
        }

        /** The rows of a trade (from, to one past), or null. */
        int[] rowsOf(String t) {
            return byTrade.get(t);
        }

        long bytes() {
            long b = 128L * trade.length;
            for (double[] m : mtm) {
                b += m == null ? 0 : 8L * m.length;
            }
            return b;
        }

        /**
         * Reads the input's columns by batch and its vectors in one pass each: a row matches the vector delivered for its trade and grid
         * index (the index as the row's number, the vector's as text), the rows then sorted by trade and grid index (the delivery order kept
         * among equals).
         */
        static PathRows read(InputTable t, List<String> cols, Control control, MemoryBudget budget) throws EngineException {
            MemoryBudget.Reservation[] hold = {null};
            try {
                PathRows p = read(t, cols, control, budget, hold);
                if (hold[0] != null) {
                    hold[0].resize(Math.max(1, p.bytes()));              // the rows as read (their vectors too): the reservation is theirs from here
                    p.hold = hold[0];
                }
                return p;
            } catch (EngineException | RuntimeException e) {
                if (hold[0] != null) {
                    hold[0].close();                                    // a file too large: everything reserved goes back
                }
                throw e;
            }
        }

        /** Reserved per batch (4,096 rows) while the columns are read: a row's arrays and its trade and index, about this many bytes. */
        private static long rowBytes(List<String> cols) {
            return 128L + 16L * cols.size();
        }

        private static PathRows read(InputTable t, List<String> cols, Control control, MemoryBudget budget, MemoryBudget.Reservation[] hold)
                throws EngineException {
            Map<String, List<Object>> parts = new HashMap<>();
            int[] size = {0};
            t.scan(new Scan(cols, Filter.ALL, 4_096), b -> {
                control.check();
                int n = b.rows();
                if (budget != null) {
                    long bytes = (size[0] + (long) n) * rowBytes(cols);
                    if (hold[0] == null) {
                        hold[0] = budget.reserve(bytes, "ccr exposure path rows");
                    } else {
                        hold[0].resize(bytes);
                    }
                }
                for (String c : cols) {
                    Object a;
                    if (NUMBERS.contains(c)) {
                        double[] d = java.util.Arrays.copyOf(b.numbers(c), n);
                        boolean[] p = new boolean[n];
                        for (int i = 0; i < n; i++) {
                            p[i] = !b.isNull(c, i);
                        }
                        a = new Object[] {d, p};
                    } else {
                        String[] s = java.util.Arrays.copyOf(b.texts(c), n);
                        for (int i = 0; i < n; i++) {
                            if (b.isNull(c, i)) {
                                s[i] = null;
                            }
                        }
                        a = s;
                    }
                    parts.computeIfAbsent(c, x -> new ArrayList<>()).add(a);
                }
                size[0] += n;
            });
            int n = size[0];
            Map<String, String[]> texts = new HashMap<>();
            Map<String, double[]> numbers = new HashMap<>();
            Map<String, boolean[]> present = new HashMap<>();
            parts.forEach((c, list) -> {
                if (NUMBERS.contains(c)) {
                    double[] all = new double[n];
                    boolean[] p = new boolean[n];
                    int at = 0;
                    for (Object o : list) {
                        Object[] dp = (Object[]) o;
                        double[] d = (double[]) dp[0];
                        System.arraycopy(d, 0, all, at, d.length);
                        System.arraycopy((boolean[]) dp[1], 0, p, at, d.length);
                        at += d.length;
                    }
                    numbers.put(c, all);
                    present.put(c, p);
                } else {
                    String[] all = new String[n];
                    int at = 0;
                    for (Object o : list) {
                        String[] s = (String[]) o;
                        System.arraycopy(s, 0, all, at, s.length);
                        at += s.length;
                    }
                    texts.put(c, all);
                }
            });
            String[] tradeCol = texts.getOrDefault("TRADE_ID", new String[n]);
            String[] runCol = texts.get("RUN_ID");                       // several runs on one date: a vector is its run's (i9a, X1)
            boolean byRun = runCol != null;
            double[] gridCol = numbers.getOrDefault("GRID_INDEX", new double[n]);
            boolean[] gridHas = present.getOrDefault("GRID_INDEX", new boolean[n]);
            String[] trade = new String[n];
            int[] k = new int[n];
            // a row reads the vector delivered under its trade and grid index as an integer, else (none, or a null one) under the index as
            // its number's text; the last vector delivered under a key is the one read
            Map<String, List<Integer>> byInt = new HashMap<>(Math.max(16, n * 4 / 3 + 1));
            Map<String, List<Integer>> byNumber = new HashMap<>(Math.max(16, n * 4 / 3 + 1));
            for (int i = 0; i < n; i++) {
                trade[i] = String.valueOf(tradeCol[i]);
                double g = gridHas[i] ? gridCol[i] : Double.NaN;
                k[i] = (int) g;
                String run = byRun ? "\u0000" + runCol[i] : "";
                byInt.computeIfAbsent(trade[i] + "\u0000" + k[i] + run, x -> new ArrayList<>(1)).add(i);
                byNumber.computeIfAbsent(trade[i] + "\u0000" + (gridHas[i] ? Double.toString(g) : "null") + run, x -> new ArrayList<>(1)).add(i);
            }
            double[][] asInt = new double[n][];
            double[][] asNumber = new double[n][];
            List<String> keys = byRun ? List.of("TRADE_ID", "GRID_INDEX", "RUN_ID") : List.of("TRADE_ID", "GRID_INDEX");
            t.vectors(new VectorScan("MTM", keys, Filter.ALL), (id, values, length, ks) -> {
                String key = ks[0] + "\u0000" + ks[1] + (byRun ? "\u0000" + ks[2] : "");
                List<Integer> a = byInt.get(key);
                List<Integer> b = byNumber.get(key);
                if (a == null && b == null) {
                    return;                                             // no row reads it
                }
                double[] v = length < 0 ? null : java.util.Arrays.copyOf(values, length);   // the host's buffer is reused: one copy, shared
                for (int r : a == null ? List.<Integer>of() : a) {
                    asInt[r] = v;
                }
                for (int r : b == null ? List.<Integer>of() : b) {
                    asNumber[r] = v;
                }
            });
            control.check();
            double[][] mtm = new double[n][];
            for (int i = 0; i < n; i++) {
                mtm[i] = asInt[i] != null ? asInt[i] : asNumber[i];
            }
            Integer[] order = new Integer[n];
            for (int i = 0; i < n; i++) {
                order[i] = i;
            }
            java.util.Arrays.sort(order, Comparator.<Integer, String>comparing(i -> trade[i]).thenComparingInt(i -> k[i]));
            String[] st = new String[n];
            int[] sk = new int[n];
            double[][] sm = new double[n][];
            for (int i = 0; i < n; i++) {
                st[i] = trade[order[i]];
                sk[i] = k[order[i]];
                sm[i] = mtm[order[i]];
            }
            texts.replaceAll((c, a) -> permute(a, order, new String[n]));
            numbers.replaceAll((c, a) -> {
                double[] o = new double[n];
                for (int i = 0; i < n; i++) {
                    o[i] = a[order[i]];
                }
                return o;
            });
            present.replaceAll((c, a) -> {
                boolean[] o = new boolean[n];
                for (int i = 0; i < n; i++) {
                    o[i] = a[order[i]];
                }
                return o;
            });
            return new PathRows(st, sk, sm, texts, numbers, present);
        }

        private static String[] permute(String[] a, Integer[] order, String[] out) {
            for (int i = 0; i < out.length; i++) {
                out[i] = a[order[i]];
            }
            return out;
        }
    }

    /** A list column as delivered (a JSON-like list or values joined by commas); a null item stays null. */
    static List<String> list(Object v) {
        List<String> out = new ArrayList<>();
        if (v == null) {
            return out;
        }
        for (String s : v.toString().replaceAll("[\\[\\]\"']", " ").split(",")) {
            String x = s.strip();
            out.add(x.isEmpty() || x.equals("null") ? null : x);
        }
        return out;
    }

    /** A run's grid, read from the run once. */
    ExposureGrid grid(Map<String, Object> runRow) {
        return grids.computeIfAbsent(String.valueOf(text(runRow, "RUN_ID")), x -> readGrid(runRow));
    }

    private ExposureGrid readGrid(Map<String, Object> run) {
        List<LocalDate> dates = new ArrayList<>();
        list(run.get("GRID_DATES")).forEach(d -> dates.add(LocalDate.parse(d)));
        List<Integer> lb = new ArrayList<>();
        list(run.get("LOOKBACK_OF")).forEach(x -> lb.add(x == null ? -1 : (int) Double.parseDouble(x)));
        LocalDate business = text(run, "BUSINESS_DATE") == null ? date : LocalDate.parse(text(run, "BUSINESS_DATE"));
        return ExposureGrid.of(business, dates, list(run.get("GRID_ROLE")), lb, list(run.get("GRID_TENORS")));
    }

    /**
     * The exposure book of the run's rows the filter lets through, built as Drishti's builder builds it; rows that do not make one run
     * (a trade in two netting sets, two rows of one grid index), and a row {@link #values} cannot use, refuse in the run's words (RSK-3105).
     */
    ExposureBook book(Filter see, Map<String, Object> runRow, CcrOptions o, Control control) throws EngineException {
        ExposureGrid g = grid(runRow);
        int p = (int) num(runRow, "PATHS");
        String runId = text(runRow, "RUN_ID");
        ExposureBook.Builder b = new ExposureBook.Builder(g, p, runId, text(runRow, "BATCH_ID"), Map.of(), o.model(), 0).float32(o.float32());
        PathRows r = paths(control);
        Set<String> failed = new java.util.HashSet<>();                 // the whole trade, never one of its points
        for (int i = 0; i < r.size(); i++) {
            final int row = i;
            if (failed(r, i) && ofRun(r, i, runId) && (see == Filter.ALL || see.test(c -> r.text(c, row)))) {
                failed.add(r.trade[i]);
            }
        }
        try {
            for (int i = 0; i < r.size(); i++) {
                final int row = i;
                if (failed.contains(r.trade[i]) || !ofRun(r, i, runId) || see != Filter.ALL && !see.test(c -> r.text(c, row))) {
                    continue;
                }
                b.row(r.trade[i], r.text("NETTING_SET", i), new String[] {r.text("COUNTERPARTY", i), r.text("LEGAL_ENTITY", i), r.text("DESK", i),
                    r.text("TT_BOOK", i), r.text("ASSET_CLASS", i), r.text("PRODUCT", i), r.text("SOURCE_SYSTEM", i)}, r.text("MATURITY_DATE", i),
                        r.number("NOTIONAL", i), r.k[i], values(r, i, g, p, runId), p);
            }
        } catch (IllegalArgumentException e) {
            throw new EngineException("RSK-3105", EngineException.Kind.REFUSED, "the run " + runId + " of " + date + " is not one run: " + e.getMessage());
        }
        control.check();
        ExposureBook.Reference ref = new ExposureBook.Reference() {
            @Override
            public CsaTerms terms(String set) {
                return CcrDay.this.terms(set, o);
            }

            @Override
            public double mtm0(String trade) {
                Double d = mtm0.get(trade);
                return d == null ? Double.NaN : d;
            }
        };
        try {
            return b.build(ref, "engine", failed.isEmpty() ? Map.of() : Map.of(FAILED_TRADES, failed.size()));
        } catch (java.io.IOException e) {
            throw new EngineException("ENG-9000", EngineException.Kind.FAILED, "the exposure book could not be built: " + e.getMessage());
        }
    }

    /** The count in {@link ExposureBook#intake} of the trades a row of which the simulator says failed: in no figure. */
    static final String FAILED_TRADES = "FAILED_TRADES";

    static int failedTrades(ExposureBook b) {
        return b.intake().get(FAILED_TRADES) instanceof Number n ? n.intValue() : 0;
    }

    /** A row the simulator says it could not value ({@code STATUS} failed). */
    private static boolean failed(PathRows r, int i) {
        return "failed".equalsIgnoreCase(r.text("STATUS", i));
    }

    /**
     * A path row's values, checked: its grid index is a point of the run's grid and its vector one finite number a path. Every path row a
     * figure is made of is read here; another row refuses (RSK-3105), naming the trade, what it has and what is needed, and is never cut,
     * moved to another point or summed.
     */
    private double[] values(PathRows r, int i, ExposureGrid g, int p, String runId) throws EngineException {
        double at = r.number("GRID_INDEX", i);
        double[] v = r.mtm[i];
        String why = null;
        if (r.text("TRADE_ID", i) == null) {
            why = "a row has no TRADE_ID and every row needs one";
        } else if (Double.isNaN(at)) {
            why = "a row has no GRID_INDEX";
        } else if (at != r.k[i] || at < 0 || at >= g.size()) {
            why = "a row has GRID_INDEX " + (at == Math.rint(at) ? String.valueOf((long) at) : String.valueOf(at));
        }
        if (why != null) {
            why += r.text("TRADE_ID", i) == null ? "" : " and the run's grid needs one of 0 to " + (g.size() - 1);
        } else if (v == null) {
            why = "its row at grid index " + r.k[i] + " has no vector (MTM) and the run's PATHS needs " + p + " values, or the STATUS failed";
        } else if (v.length != p) {
            why = "its vector at grid index " + r.k[i] + " holds " + v.length + " values and the run's PATHS needs " + p;
        } else {
            double sum = 0;
            for (double x : v) {
                sum += x * 0;                                           // 0 for finite numbers, NaN once one is not
            }
            if (sum != 0) {
                int j = 0;
                while (Double.isFinite(v[j])) {
                    j++;
                }
                why = "its vector at grid index " + r.k[i] + " holds " + v[j] + " at path " + j + " and every path needs a finite number";
            }
        }
        if (why == null) {
            return v;
        }
        String set = r.text("NETTING_SET", i);
        throw new EngineException("RSK-3105", EngineException.Kind.REFUSED, "the run " + runId + " of " + date + " has a row the engine cannot use: the trade "
                + r.trade[i] + (set == null ? "" : " (netting set " + set + ")") + ": " + why);
    }

    /** A set's terms from its CSA and balance, as Drishti's loader reads them (a balance without positions: its NET). */
    CsaTerms terms(String set, CcrOptions o) {
        Map<String, Object> s = sets.get(set);
        Map<String, Object> bal = s == null || text(s, "COLLATERAL_BALANCE") == null ? null : balances.get(text(s, "COLLATERAL_BALANCE"));
        double held = bal == null ? 0 : nz(num(bal, "NET"));
        double im = bal == null || !o.im() ? 0 : nz(num(bal, "IM_HELD"));
        Map<String, Object> csa = s == null || text(s, "CSA") == null ? null : csas.get(text(s, "CSA"));
        if (csa == null) {
            return new CsaTerms(null, 0, 0, 0, 0, 0, 0, 0, 1, false, held, im);
        }
        double mta = nz(num(csa, "MTA"));
        double mtaThem = csa.containsKey("MTA_THEM") ? nz(num(csa, "MTA_THEM")) : mta;
        double mtaUs = csa.containsKey("MTA_US") ? nz(num(csa, "MTA_US")) : mta;
        int mpor = csa.containsKey("MPOR_DAYS") ? (int) num(csa, "MPOR_DAYS") : 10;
        int freq = csa.containsKey("MARGIN_FREQUENCY_DAYS") ? (int) num(csa, "MARGIN_FREQUENCY_DAYS") : 1;
        String type = String.valueOf(text(csa, "MARGIN_TYPE"));
        return new CsaTerms(text(csa, "CSA_ID"), nz(num(csa, "THRESHOLD_THEM")), nz(num(csa, "THRESHOLD_US")), mtaThem, mtaUs,
                nz(num(csa, "INDEPENDENT_AMOUNT")), nz(num(csa, "ROUNDING")), mpor, freq, type.contains("VM"), held, im);
    }

    private static double nz(double d) {
        return Double.isNaN(d) ? 0 : d;
    }

    /** The bytes the date holds: its reference rows, and its paths and the limits once read. */
    long bytes() {
        PathRows p = paths;
        CcrExtras.Limits l = limits;
        return bytes + (p == null ? 0 : p.bytes()) + (l == null ? 0 : l.bytes());
    }

    /**
     * The trades' full paths on a run (grid points x paths, a row the date lacks zero), each a new array, for pieces that are part of a
     * netting set; every row of the trade on that run, whatever the viewer (as the paths are read for a cut set).
     */
    Map<String, double[]> tradePaths(Map<String, Object> runRow, java.util.Collection<String> ids, Control control) throws EngineException {
        ExposureGrid g;
        try {
            g = grid(runRow);
        } catch (RuntimeException e) {
            return Map.of();
        }
        int p = (int) num(runRow, "PATHS");
        String runId = text(runRow, "RUN_ID");
        PathRows paths = paths(control);
        Map<String, double[]> out = new HashMap<>();
        for (String id : new java.util.HashSet<>(ids)) {
            int[] at = paths.rowsOf(id);
            if (at == null) {
                continue;
            }
            boolean failed = false;                                     // a trade with a failed row is in no figure, whole
            for (int i = at[0]; i < at[1]; i++) {
                failed |= failed(paths, i) && ofRun(paths, i, runId);
            }
            for (int i = at[0]; i < at[1] && !failed; i++) {
                if (ofRun(paths, i, runId)) {
                    double[] tp = out.computeIfAbsent(id, x -> new double[g.size() * p]);
                    System.arraycopy(values(paths, i, g, p, runId), 0, tp, paths.k[i] * p, p);
                }
            }
        }
        return out;
    }
}
