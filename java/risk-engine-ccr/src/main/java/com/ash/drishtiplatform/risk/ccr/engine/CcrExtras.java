/*
 * Project Drishti · Any data. Any domain. One grammar.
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
import com.ash.drishtiplatform.api.engine.Missing;
import com.ash.drishtiplatform.api.engine.Scan;
import com.ash.drishtiplatform.api.engine.Snapshot;
import com.ash.drishtiplatform.quant.exposure.TenorBucket;
import com.ash.drishtiplatform.quant.simm.SimmInput;
import com.ash.drishtiplatform.quant.simm.SimmParams;
import com.ash.drishtiplatform.risk.kernel.io.InputRows;
import com.ash.drishtiplatform.risk.kernel.io.InputRows.Spec;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;

/**
 * The CCR engine's inputs beyond the paths and the terms, in two groups each read at the first output that needs it (never at the open of
 * a session that does not ask for it), in the canonical order (each sorted by its key): {@link Limits}, the credit limits with their
 * tenor buckets (the counterparty summary, the tree and the pre-deal check); {@link SimmInputs}, the sensitivity elements with their
 * factors' SIMM mapping, the bank's SIMM parameter files and the FX mids (SIMM). Every one is optional; an output that needs one that is
 * absent answers NOT_FOUND naming it. What a group derives from its rows once (the factors by name, the elements by sensitivity, each
 * version's parsed parameters) is session state, kept with it and released with the session (ENGINE_SPEC 8.6 rule 5).
 */
final class CcrExtras {

    static final String LIMIT = "credit-limit";
    static final String BUCKET = "credit-limit-bucket";
    static final String SENSITIVITY = "sensitivity-element";
    static final String FACTOR = "risk-factor";
    static final String SIMM = "simm-parameters";
    static final String FX_SPOT = "fx-spot";

    static final Map<String, Spec> SPECS = Map.of(
            LIMIT, new Spec(LIMIT, "risk/credit-limit@1", List.of("LIMIT_ID"), List.of("LIMIT_ID", "COUNTERPARTY", "LIMIT"), Set.of("LIMIT")),
            BUCKET, new Spec(BUCKET, "risk/credit-limit-bucket@1", List.of("LIMIT_ID", "BUCKET"), List.of("LIMIT_ID", "BUCKET", "LIMIT"), Set.of("LIMIT")),
            SENSITIVITY, new Spec(SENSITIVITY, "risk/sensitivity-element@1", List.of("SENSITIVITY_ID", "ELEMENT"),
                    List.of("SENSITIVITY_ID", "RISK_FACTOR", "MEASURE", "VALUE"), Set.of("ELEMENT", "VALUE", "IMPLIED_VOL")),
            FACTOR, new Spec(FACTOR, "risk/risk-factor@1", List.of("RISK_FACTOR"), List.of("RISK_FACTOR", "SIMM_RISK_CLASS"), Set.of()),
            SIMM, new Spec(SIMM, "risk/simm-parameters@1", List.of("VERSION"), List.of("VERSION", "TEXT"), Set.of()),
            FX_SPOT, new Spec(FX_SPOT, "market/fx-spot@1", List.of("PAIR"), List.of("PAIR", "MID"), Set.of("MID")));

    /** The inputs of each group. */
    static final List<String> LIMIT_INPUTS = List.of(LIMIT, BUCKET);
    static final List<String> SIMM_INPUTS = List.of(SENSITIVITY, FACTOR, SIMM, FX_SPOT);

    /** A counterparty's credit limit: its id, amount (USD), measure and tenor buckets. */
    record Limit(String id, String counterparty, double amount, String measure, List<TenorBucket> buckets) {}

    private CcrExtras() {
    }

    /** The credit limits by counterparty (the first by id: one per counterparty) and what of them the date does not have. */
    record Limits(Map<String, Limit> limits, Map<String, Missing> missing) {

        static Limits read(Snapshot snapshot, Inputs inputs, Control control) throws EngineException {
            Map<String, Missing> missing = new TreeMap<>();
            List<Map<String, Object>> limitRows = InputRows.read(SPECS.get(LIMIT), inputs, snapshot, missing, control, List.of());
            List<Map<String, Object>> bucketRows = InputRows.read(SPECS.get(BUCKET), inputs, snapshot, missing, control, List.of());
            Map<String, List<TenorBucket>> buckets = new TreeMap<>();
            for (Map<String, Object> r : bucketRows) {
                double v = InputRows.number(r, "LIMIT");
                TenorBucket b = Double.isNaN(v) || v <= 0 ? null : TenorBucket.of(InputRows.text(r, "BUCKET"), v);
                if (b != null) {
                    buckets.computeIfAbsent(InputRows.text(r, "LIMIT_ID"), x -> new ArrayList<>()).add(b);
                }
            }
            Map<String, Limit> limits = new TreeMap<>();
            for (Map<String, Object> r : limitRows) {
                double amount = InputRows.number(r, "LIMIT");
                String cp = InputRows.text(r, "COUNTERPARTY");
                if (cp == null || !(amount > 0)) {
                    continue;
                }
                String id = InputRows.text(r, "LIMIT_ID");
                List<TenorBucket> bs = new ArrayList<>(buckets.getOrDefault(id, List.of()));
                bs.sort((a, b) -> Double.compare(a.from(), b.from()));
                limits.putIfAbsent(cp, new Limit(id, cp, amount, InputRows.text(r, "MEASURE"), List.copyOf(bs)));
            }
            return new Limits(Map.copyOf(limits), Map.copyOf(missing));
        }

        long bytes() {
            return 256L * limits.size();
        }
    }

    /**
     * SIMM's inputs: the sensitivity elements (in their key's order, held by column: {@link Elements}), the factors' SIMM mapping by name,
     * the parameter files by version and the FX mids (USD per unit). Built once from them: the elements' rows by sensitivity id (in row
     * order), the sensitivity index a host resolves its scopes to ({@code simm-index}: each id once, in key order) and each version's
     * parameters as the method parses them without overrides.
     */
    static final class SimmInputs {
        final Elements elements;
        final Map<String, SimmInput.Factor> factors;
        final Map<String, String> simmFiles;
        final Map<String, Double> usdPer;
        final Map<String, Missing> missing;
        /** The sensitivity ids in key order, each once: the ordinals of {@code simm-index}. */
        final String[] ids;
        /** Each id's element rows (ascending), by its ordinal. */
        private final int[][] rowsById;
        private final Map<String, Integer> ordinal;
        private final Map<String, SimmParams> parsed = new java.util.concurrent.ConcurrentHashMap<>();
        /** The viewer's index (the ordinals of the ids it sees a row of), by visibility signature. */
        private final Map<String, int[]> visible = new java.util.concurrent.ConcurrentHashMap<>();
        private final long bytes;

        private SimmInputs(Elements elements, Map<String, SimmInput.Factor> factors, Map<String, String> simmFiles, Map<String, Double> usdPer,
                Map<String, Missing> missing) {
            this.elements = elements;
            this.factors = factors;
            this.simmFiles = simmFiles;
            this.usdPer = usdPer;
            this.missing = missing;
            List<String> ids = new ArrayList<>();
            List<int[]> rows = new ArrayList<>();
            Map<String, Integer> ord = new HashMap<>();
            int n = elements.size();
            for (int i = 0; i < n; ) {                                    // the rows are in key order: an id's rows are one run
                String id = elements.text(i, "SENSITIVITY_ID");
                int j = i + 1;
                while (j < n && java.util.Objects.equals(id, elements.text(j, "SENSITIVITY_ID"))) {
                    j++;
                }
                if (id != null) {
                    Integer had = ord.get(id);
                    int[] r = new int[j - i];
                    for (int k = 0; k < r.length; k++) {
                        r[k] = i + k;
                    }
                    if (had == null) {
                        ord.put(id, ids.size());
                        ids.add(id);
                        rows.add(r);
                    } else {                                             // not one run (a key the sort keeps apart): merged, ascending
                        int[] a = rows.get(had);
                        int[] m = java.util.Arrays.copyOf(a, a.length + r.length);
                        System.arraycopy(r, 0, m, a.length, r.length);
                        java.util.Arrays.sort(m);
                        rows.set(had, m);
                    }
                }
                i = j;
            }
            this.ids = ids.toArray(new String[0]);
            this.rowsById = rows.toArray(new int[0][]);
            this.ordinal = ord;
            long b = elements.bytes() + 256L * factors.size() + 48L * this.ids.length + 4L * n + 64L * ord.size();
            for (String f : simmFiles.values()) {
                b += 2L * f.length();
            }
            this.bytes = b;
        }

        static SimmInputs read(Snapshot snapshot, Inputs inputs, Control control) throws EngineException {
            Map<String, Missing> missing = new TreeMap<>();
            Map<String, List<Map<String, Object>>> rows = new TreeMap<>();
            Elements elements = Elements.EMPTY;
            for (String name : SIMM_INPUTS) {
                if (name.equals(SENSITIVITY)) {
                    elements = Elements.read(SPECS.get(name), inputs, snapshot, missing, control);
                    continue;
                }
                rows.put(name, InputRows.read(SPECS.get(name), inputs, snapshot, missing, control, List.of()));
            }
            Map<String, SimmInput.Factor> factors = new TreeMap<>();
            for (Map<String, Object> r : rows.get(FACTOR)) {
                String name = InputRows.text(r, "RISK_FACTOR");
                factors.put(name, new SimmInput.Factor(name, InputRows.text(r, "SIMM_RISK_CLASS"), InputRows.text(r, "FACTOR_TYPE"),
                        InputRows.text(r, "SIMM_BUCKET"), InputRows.text(r, "QUALIFIER"), InputRows.text(r, "SIMM_LABEL1"),
                        InputRows.text(r, "SIMM_LABEL2"), InputRows.text(r, "SENIORITY")));
            }
            Map<String, String> files = new TreeMap<>();
            for (Map<String, Object> r : rows.get(SIMM)) {
                files.put(InputRows.text(r, "VERSION"), String.valueOf(r.get("TEXT")));
            }
            Map<String, Double> usdPer = new TreeMap<>();
            usdPer.put("USD", 1.0);
            for (Map<String, Object> r : rows.get(FX_SPOT)) {
                String p = String.valueOf(InputRows.text(r, "PAIR")).replace("FX-", "").replace("/", "").toUpperCase(Locale.ROOT);
                double mid = InputRows.number(r, "MID");
                if (mid > 0 && p.length() == 6 && p.endsWith("USD")) {
                    usdPer.put(p.substring(0, 3), mid);
                } else if (mid > 0 && p.length() == 6 && p.startsWith("USD")) {
                    usdPer.put(p.substring(3), 1 / mid);
                }
            }
            return new SimmInputs(elements, java.util.Collections.unmodifiableMap(factors), Map.copyOf(files), Map.copyOf(usdPer),
                    Map.copyOf(missing));
        }

        /** The element rows of these sensitivity ids, in the input's row order. */
        int[] rowsOf(java.util.Collection<String> ids) {
            int n = 0;
            List<int[]> parts = new ArrayList<>();
            for (String id : ids) {
                Integer o = ordinal.get(id);
                if (o != null) {
                    parts.add(rowsById[o]);
                    n += rowsById[o].length;
                }
            }
            return joined(parts, n);
        }

        /**
         * The viewer's sensitivity index: the ids it sees a row of, in key order, as positions in {@link #ids} (its {@code simm-index}: the
         * viewer's ordinal k is the id {@code ids[visibleIds[k]]}), read once a visibility.
         */
        int[] visibleIds(Filter see, String signature) {
            boolean all = see == null || see == Filter.ALL;
            return visible.computeIfAbsent(all ? "\u0000all" : signature, k -> {
                int[] out = new int[ids.length];
                int n = 0;
                for (int o = 0; o < ids.length; o++) {
                    for (int r : rowsById[o]) {
                        if (all || elements.visible(see, r)) {
                            out[n++] = o;
                            break;
                        }
                    }
                }
                return java.util.Arrays.copyOf(out, n);
            });
        }

        /** The element rows of these ordinals of {@link #ids} (each counted once), in the input's row order. */
        int[] rowsOfOrdinals(int[] ordinals) {
            java.util.BitSet seen = new java.util.BitSet(ids.length);
            int n = 0;
            List<int[]> parts = new ArrayList<>();
            for (int o : ordinals) {
                if (!seen.get(o)) {
                    seen.set(o);
                    parts.add(rowsById[o]);
                    n += rowsById[o].length;
                }
            }
            return joined(parts, n);
        }

        private static int[] joined(List<int[]> parts, int n) {
            int[] out = new int[n];
            int at = 0;
            for (int[] r : parts) {
                System.arraycopy(r, 0, out, at, r.length);
                at += r.length;
            }
            java.util.Arrays.sort(out);
            return out;
        }

        /** A version's parameters as the method parses them without overrides, parsed once (a file it refuses is refused on every ask). */
        SimmParams parameters(String version) {
            SimmParams p = parsed.get(version);
            if (p == null) {
                try {
                    p = SimmParams.parse(simmFiles.get(version).getBytes(StandardCharsets.UTF_8), Map.of(), com.ash.drishtiplatform.api.engine.text.StrictYaml::read);
                } catch (com.ash.drishtiplatform.quant.QuantException e) {
                    throw com.ash.drishtiplatform.risk.kernel.QuantCodes.coded(e);
                }
                parsed.putIfAbsent(version, p);
            }
            return p;
        }

        long bytes() {
            return bytes;
        }
    }

    /**
     * The sensitivity elements by column (SIMM heap, i9a E2): a text column one array of shared strings (each distinct value of a column
     * held once), a number column one array of doubles with its present cells; no map a row, nothing boxed. Read as {@link InputRows}
     * reads an input (every column, the number columns as numbers, the rows in the key's order, the scan's order among equals), each cell
     * then read as {@link InputRows#text} and {@link InputRows#number} read a row's cell: the same values to the bit.
     */
    static final class Elements {
        static final Elements EMPTY = new Elements(0, Map.of(), Map.of(), Map.of());

        private final int n;
        private final Map<String, String[]> texts;
        private final Map<String, double[]> numbers;
        private final Map<String, boolean[]> present;

        private Elements(int n, Map<String, String[]> texts, Map<String, double[]> numbers, Map<String, boolean[]> present) {
            this.n = n;
            this.texts = texts;
            this.numbers = numbers;
            this.present = present;
        }

        int size() {
            return n;
        }

        /** The cell as {@link InputRows#text} reads a row's: null when absent or empty, an integral number without its fraction. */
        String text(int row, String column) {
            String[] t = texts.get(column);
            if (t != null) {
                String s = t[row];
                return s == null || s.isEmpty() ? null : s;
            }
            double[] d = numbers.get(column);
            if (d == null || !present.get(column)[row]) {
                return null;
            }
            double v = d[row];
            String s = v == Math.rint(v) && !Double.isInfinite(v) ? Long.toString((long) v) : Double.toString(v);
            return s.isEmpty() ? null : s;
        }

        /** The cell as {@link InputRows#number} reads a row's: NaN when absent or not a number. */
        double number(int row, String column) {
            double[] d = numbers.get(column);
            if (d != null) {
                return present.get(column)[row] ? d[row] : Double.NaN;
            }
            String[] t = texts.get(column);
            if (t == null || t[row] == null) {
                return Double.NaN;
            }
            try {
                return Double.parseDouble(t[row].strip());
            } catch (NumberFormatException e) {
                return Double.NaN;
            }
        }

        /** True when the filter lets the row through ({@link InputRows#visible} on its cells). */
        boolean visible(Filter see, int row) {
            return see == null || see == Filter.ALL || see.test(c -> text(row, c));
        }

        /** The heap the columns take: each array, each distinct string once. */
        long bytes() {
            long b = 256;
            java.util.Set<String> seen = java.util.Collections.newSetFromMap(new java.util.IdentityHashMap<>());
            for (String[] t : texts.values()) {
                b += 16 + 4L * t.length;
                for (String s : t) {
                    if (s != null && seen.add(s)) {
                        b += 40 + s.length();
                    }
                }
            }
            for (double[] d : numbers.values()) {
                b += 16 + 8L * d.length;
            }
            for (boolean[] p : present.values()) {
                b += 16 + p.length;
            }
            return b;
        }

        static Elements read(Spec s, Inputs inputs, Snapshot snapshot, Map<String, Missing> missing, Control control) throws EngineException {
            InputTable t = InputRows.usable(s, inputs, snapshot, missing);
            if (t == null) {
                return EMPTY;
            }
            List<String> cols = new ArrayList<>(new java.util.TreeSet<>(t.columns()));
            Map<String, List<Object>> parts = new HashMap<>();
            Map<String, Map<String, String>> dictionary = new HashMap<>();
            int[] size = {0};
            t.scan(new Scan(List.copyOf(cols), Filter.ALL, 4_096), b -> {
                control.check();
                int rows = b.rows();
                for (String c : cols) {
                    if (s.numbers().contains(c)) {
                        double[] d = new double[rows];
                        boolean[] p = new boolean[rows];
                        for (int i = 0; i < rows; i++) {
                            if (!b.isNull(c, i)) {
                                p[i] = true;
                                d[i] = number(b, c, i);
                            }
                        }
                        parts.computeIfAbsent(c, x -> new ArrayList<>()).add(new Object[] {d, p});
                    } else {
                        Map<String, String> dict = dictionary.computeIfAbsent(c, x -> new HashMap<>());
                        String[] a = new String[rows];
                        for (int i = 0; i < rows; i++) {
                            if (!b.isNull(c, i)) {
                                String v = text(b, c, i);
                                a[i] = v == null ? null : dict.computeIfAbsent(v, x -> x);   // one copy of each distinct value
                            }
                        }
                        parts.computeIfAbsent(c, x -> new ArrayList<>()).add(a);
                    }
                }
                size[0] += rows;
            });
            int n = size[0];
            Map<String, String[]> texts = new HashMap<>();
            Map<String, double[]> numbers = new HashMap<>();
            Map<String, boolean[]> present = new HashMap<>();
            for (String c : cols) {
                List<Object> list = parts.getOrDefault(c, List.of());
                if (s.numbers().contains(c)) {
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
                        String[] a = (String[]) o;
                        System.arraycopy(a, 0, all, at, a.length);
                        at += a.length;
                    }
                    texts.put(c, all);
                }
            }
            // the rows in the key's order as InputRows sorts them (a stable sort: the scan's order among equals)
            Integer[] order = new Integer[n];
            for (int i = 0; i < n; i++) {
                order[i] = i;
            }
            java.util.Arrays.sort(order, (x, y) -> {
                for (String k : s.key()) {
                    int c = compare(cell(texts, numbers, present, k, x), cell(texts, numbers, present, k, y));
                    if (c != 0) {
                        return c;
                    }
                }
                return 0;
            });
            texts.replaceAll((c, a) -> {
                String[] o = new String[n];
                for (int i = 0; i < n; i++) {
                    o[i] = a[order[i]];
                }
                return o;
            });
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
            return new Elements(n, Map.copyOf(texts), Map.copyOf(numbers), Map.copyOf(present));
        }

        /** A key cell as InputRows keeps it in a row: a number column's Double (absent: null), a text column's text as delivered. */
        private static Object cell(Map<String, String[]> texts, Map<String, double[]> numbers, Map<String, boolean[]> present, String c, int row) {
            double[] d = numbers.get(c);
            if (d != null) {
                return present.get(c)[row] ? (Object) d[row] : null;
            }
            String[] t = texts.get(c);
            return t == null ? null : t[row];
        }

        private static int compare(Object a, Object b) {
            if (a == null || b == null) {
                return a == null ? (b == null ? 0 : -1) : 1;
            }
            if (a instanceof Double x && b instanceof Double y) {
                return Double.compare(x, y);
            }
            return String.valueOf(a).compareTo(String.valueOf(b));
        }

        private static double number(Batch b, String c, int i) {
            try {
                return b.numbers(c)[i];
            } catch (IllegalArgumentException | UnsupportedOperationException e) {
                try {
                    return b.integers(c)[i];
                } catch (IllegalArgumentException | UnsupportedOperationException e2) {
                    String s = b.texts(c)[i];
                    return s == null || s.isBlank() ? Double.NaN : Double.parseDouble(s.strip());
                }
            }
        }

        private static String text(Batch b, String c, int i) {
            try {
                return b.texts(c)[i];
            } catch (IllegalArgumentException | UnsupportedOperationException e) {
                try {
                    return Long.toString(b.integers(c)[i]);
                } catch (IllegalArgumentException | UnsupportedOperationException e2) {
                    try {
                        return Boolean.toString(b.flags(c)[i]);
                    } catch (IllegalArgumentException | UnsupportedOperationException e3) {
                        double d = b.numbers(c)[i];
                        return d == Math.rint(d) && !Double.isInfinite(d) ? Long.toString((long) d) : Double.toString(d);
                    }
                }
            }
        }
    }
}
