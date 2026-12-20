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
package com.ash.drishtiplatform.risk.ccr.calc;

import com.ash.drishtiplatform.quant.exposure.CsaTerms;
import com.ash.drishtiplatform.quant.exposure.ExposureGrid;
import com.ash.drishtiplatform.quant.exposure.ExposureMath;
import com.ash.drishtiplatform.risk.kernel.vector.Vectors;
import java.io.IOException;
import java.time.LocalDate;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.TreeMap;
import java.util.concurrent.ConcurrentHashMap;

/**
 * One business date of the exposure engine in memory (EXPOSURE_GUIDE.md section 26.1): the run's grid, every netting set with its CSA terms and its
 * value, exposure and negative exposure matrices (float64 rows on the heap, or float32 rows when asked), and
 * the index of the trades (ordered by netting set, then trade id, so a set's trades are one run of ordinals). Trade paths are not kept:
 * they are read from the lake when a scope needs them ({@link TradePaths}). Built by {@link Builder} from the date's rows as the lake
 * streams them, Safe for any number of concurrent readers.
 */
public final class ExposureBook implements AutoCloseable {

    /**
     * A netting set.
     *
     * @param from its first trade ordinal, {@code to} one past its last
     * @param v0 its value today (the sum of its trades' MtM on the business date)
     * @param lifeYears its longest remaining maturity in years
     * @param flags what the load found about it ({@code incomplete}, {@code MPOR_MISMATCH}, {@code standalone} ...)
     */
    public record SetInfo(String id, String counterparty, String legalEntity, CsaTerms csa, double v0, int from, int to, double lifeYears,
            List<String> flags) {}

    /** A trade of the date (its row's columns). */
    public record TradeInfo(String id, int set, String counterparty, String legalEntity, String desk, String book, String assetClass,
            String product, String sourceSystem, String maturity, double notional, double mtm0, double lifeYears, Map<String, String> attributes) {

        public TradeInfo {
            attributes = attributes == null ? Map.of() : attributes;
        }

        /**
         * The level columns of the configured column hierarchies the trade's rows carried (2.9.5, {@code LIMIT_LETTER}): column to value;
         * empty when no hierarchy is built from columns.
         */
        public String attribute(String column) {
            return attributes.get(column);
        }
    }

    /** Where the trades' paths come from when a scope needs them (the lake): {@code G x P} per trade, an absent row zero. */
    @FunctionalInterface
    public interface TradePaths {
        Map<String, double[]> read(java.util.Collection<String> tradeIds);
    }

    /** What the builder needs that the rows do not carry: each set's CSA terms and holdings, each trade's MtM today, a set's flags. */
    public interface Reference {
        CsaTerms terms(String set);

        /** The trade's MtM on the business date; NaN when unknown (then its paths' mean at the first grid date stands in). */
        double mtm0(String trade);

        default List<String> flags(String set) {
            return List.of();
        }
    }

    private final ExposureGrid grid;
    private final int paths;
    private final String runId;
    private final String batchId;
    private final Map<String, Object> run;
    private final List<SetInfo> sets;
    private final List<TradeInfo> trades;
    private final Map<String, Integer> setIndex = new HashMap<>();
    private final Map<String, Integer> tradeIndex = new HashMap<>();
    private final Map<String, Integer> tradeIndexLower = new HashMap<>();
    private final Vectors v;
    private final Vectors e;
    private final Vectors n;
    private final ExposureMath.Model model;
    private final String tier;
    private final Map<String, Object> intake;
    /** Answers the calc keeps per canonical scope and parameters (the date's own cache: dropped with it). */
    final Map<String, Object> memo = new ConcurrentHashMap<>();

    ExposureBook(ExposureGrid grid, int paths, String runId, String batchId, Map<String, Object> run, List<SetInfo> sets, List<TradeInfo> trades,
            Vectors v, Vectors e, Vectors n, ExposureMath.Model model, String tier, Map<String, Object> intake) {
        this.grid = grid;
        this.paths = paths;
        this.runId = runId;
        this.batchId = batchId;
        this.run = run == null ? Map.of() : Collections.unmodifiableMap(new LinkedHashMap<>(run));
        this.sets = List.copyOf(sets);
        this.trades = List.copyOf(trades);
        for (int s = 0; s < sets.size(); s++) {
            setIndex.put(sets.get(s).id(), s);
        }
        for (int t = 0; t < trades.size(); t++) {
            tradeIndex.put(trades.get(t).id(), t);
            tradeIndexLower.putIfAbsent(trades.get(t).id().toLowerCase(Locale.ROOT), t);
        }
        this.v = v;
        this.e = e;
        this.n = n;
        this.model = model;
        this.tier = tier;
        this.intake = intake == null ? Map.of() : intake;
    }

    public ExposureGrid grid() {
        return grid;
    }

    public LocalDate businessDate() {
        return grid.businessDate();
    }

    /** P, the paths of the run. */
    public int paths() {
        return paths;
    }

    public String runId() {
        return runId;
    }

    public String batchId() {
        return batchId;
    }

    /** The run's record (its {@code simulation-run} row). */
    public Map<String, Object> run() {
        return run;
    }

    public List<SetInfo> sets() {
        return sets;
    }

    public SetInfo set(int s) {
        return sets.get(s);
    }

    public int setOrdinal(String id) {
        Integer i = id == null ? null : setIndex.get(id.toUpperCase(Locale.ROOT));
        if (i == null && id != null) {
            i = setIndex.get(id);
        }
        return i == null ? -1 : i;
    }

    public List<TradeInfo> trades() {
        return trades;
    }

    public TradeInfo trade(int t) {
        return trades.get(t);
    }

    /** A trade's ordinal by its id, exactly or ignoring case (a booking system's ids are text); -1 when the date has none. */
    public int tradeOrdinal(String id) {
        Integer i = tradeIndex.get(id);
        if (i == null && id != null) {
            i = tradeIndexLower.get(id.toLowerCase(Locale.ROOT));
        }
        return i == null ? -1 : i;
    }

    /** The default collateral model the exposure matrices were built with. */
    public ExposureMath.Model model() {
        return model;
    }

    /** {@code heap} (float64) or {@code heap-float32}. */
    public String tier() {
        return tier;
    }

    /** What the load counted (rows rejected, trades incomplete, failed, proxied ...). */
    public Map<String, Object> intake() {
        return intake;
    }

    /** A set's value matrix, {@code G x P}, in double. */
    public double[] value(int s) {
        double[] out = new double[grid.size() * paths];
        rows(v, s * grid.size(), grid.size(), out);
        return out;
    }

    /** {@code acc += E} of set s ({@code G_primary x P}). */
    public void addExposure(int s, double[] acc) {
        addRows(e, s * grid.primaryCount(), grid.primaryCount(), acc);
    }

    /** {@code acc += N} of set s. */
    public void addNegative(int s, double[] acc) {
        addRows(n, s * grid.primaryCount(), grid.primaryCount(), acc);
    }

    /** A set's exposure matrix ({@code G_primary x P}) under the default model. */
    public double[] exposure(int s) {
        double[] out = new double[grid.primaryCount() * paths];
        addExposure(s, out);
        return out;
    }

    /** {@code acc += max(V, 0)} of set s at the primary dates (its exposure without collateral). */
    public void addPositive(int s, double[] acc) {
        double[] row = new double[paths];
        int base = s * grid.size();
        for (int i = 0; i < grid.primaryCount(); i++) {
            v.copy(base + grid.primaryAt(i), row);
            for (int j = 0; j < paths; j++) {
                acc[i * paths + j] += Math.max(row[j], 0);
            }
        }
    }

    private void rows(Vectors m, int first, int count, double[] out) {
        double[] row = new double[paths];
        for (int r = 0; r < count; r++) {
            m.copy(first + r, row);
            System.arraycopy(row, 0, out, r * paths, paths);
        }
    }

    private void addRows(Vectors m, int first, int count, double[] acc) {
        double[] row = new double[paths];
        for (int r = 0; r < count; r++) {
            m.copy(first + r, row);
            int off = r * paths;
            for (int j = 0; j < paths; j++) {
                acc[off + j] += row[j];
            }
        }
    }

    /**
     * The heap bytes this book holds (VAR_GUIDE.md section 26.8, the byte safety net): per trade its record and index entries (about
     * 600 bytes), per netting set about 400, and the matrices when they are on the heap (the mapped tier's are its hot file's pages).
     */
    public long heapBytes() {
        return 4096L + 600L * trades.size() + 400L * sets.size() + matrixBytes();
    }

    /** Bytes the matrices take where they are kept. */
    public long matrixBytes() {
        return v.bytes() + e.bytes() + n.bytes();
    }

    @Override
    public void close() {
        // the matrices are on the heap: nothing to release
    }

    // ------------------------------------------------------------------------------------------------------------- building a date

    /** Raised when a date's matrices would exceed the memory budget (never loaded in part). */
    public static final class BudgetExceeded extends IllegalStateException {
        public BudgetExceeded(String m) {
            super(m);
        }
    }

    /**
     * Builds a date from its rows as the lake streams them (in any order): each row's values added into its netting set's value matrix
     * in double; at the end each set's collateral, exposure and negative exposure under the default model, then the hot file (or the
     * heap). A trade with no netting set is a set of its own ({@code TRD~<trade>}, standalone).
     */
    public static final class Builder {
        private final ExposureGrid grid;
        private final int paths;
        private final String runId;
        private final String batchId;
        private final Map<String, Object> run;
        private final ExposureMath.Model model;
        private final long budgetBytes;
        private final Map<String, double[]> values = new TreeMap<>();
        private final Map<String, String[]> setCols = new HashMap<>();
        private final Map<String, TradeRow> tradeRows = new HashMap<>();
        private List<String> attributeColumns = List.of();
        private long bytes;

        private static final class TradeRow {
            String set;
            String[] cols;
            String maturity;
            double notional;
            int lastIndex = -1;
            double firstMean = Double.NaN;
            final java.util.BitSet seen = new java.util.BitSet();
        }

        public Builder(ExposureGrid grid, int paths, String runId, String batchId, Map<String, Object> run, ExposureMath.Model model, long budgetBytes) {
            this.grid = grid;
            this.paths = paths;
            this.runId = runId;
            this.batchId = batchId;
            this.run = run;
            this.model = model;
            this.budgetBytes = budgetBytes <= 0 ? Long.MAX_VALUE : budgetBytes;
        }

        public int paths() {
            return paths;
        }

        private boolean float32;

        /**
         * Keeps the heap matrices as float32 rows, each value rounded once as a mapped tier's hot file stores it and read into float64 as
         * the hot file's rows are read (R2 MC-12: a host whose exposure tier is mapped and the engine then agree to the bit).
         */
        public Builder float32(boolean on) {
            this.float32 = on;
            return this;
        }

        /**
         * The level columns of the configured column hierarchies (2.9.5): a row's {@code cols} carry their values after the seven fixed
         * columns, in this order, kept as each trade's {@link TradeInfo#attributes()}.
         */
        public Builder attributeColumns(List<String> columns) {
            this.attributeColumns = List.copyOf(columns);
            return this;
        }

        public List<String> attributeColumns() {
            return attributeColumns;
        }

        private Map<String, String> attributes(String[] cols) {
            if (attributeColumns.isEmpty()) {
                return Map.of();
            }
            Map<String, String> out = new LinkedHashMap<>();
            for (int i = 0; i < attributeColumns.size(); i++) {
                String v = 7 + i < cols.length ? cols[7 + i] : null;
                if (v != null) {
                    out.put(attributeColumns.get(i), v);
                }
            }
            return out;
        }

        /**
         * One row: a trade's values at grid index k.
         *
         * @param cols the trade's columns: counterparty, legal entity, desk, book, asset class, product, source system, then the
         *     {@link #attributeColumns} (2.9.5)
         */
        public void row(String trade, String nettingSet, String[] cols, String maturity, double notional, int k, double[] values, int length) {
            String set = nettingSet == null || nettingSet.isBlank() ? "TRD~" + trade : nettingSet.trim();
            TradeRow t = tradeRows.computeIfAbsent(trade, x -> new TradeRow());
            if (t.set == null) {
                t.set = set;
                t.cols = cols.clone();
                t.maturity = maturity;
                t.notional = notional;
            } else if (!t.set.equals(set)) {
                throw new IllegalArgumentException("the trade " + trade + " is in two netting sets on one date (" + t.set + ", " + set + ")");
            }
            if (t.seen.get(k)) {
                throw new IllegalArgumentException("the trade " + trade + " has two rows of grid index " + k + " on one date");
            }
            t.seen.set(k);
            t.lastIndex = Math.max(t.lastIndex, k);
            setCols.putIfAbsent(set, new String[] {cols[0], cols[1]});
            double[] acc = this.values.get(set);
            if (acc == null) {
                long need = (long) grid.size() * paths * Double.BYTES;
                if (bytes + need > budgetBytes) {
                    throw new BudgetExceeded("the netting sets' value matrices of " + grid.businessDate() + " need more than " + budgetBytes / (1 << 20)
                            + " MB");
                }
                bytes += need;
                acc = new double[grid.size() * paths];
                this.values.put(set, acc);
            }
            int off = k * paths;
            for (int j = 0; j < length; j++) {
                acc[off + j] += values[j];
            }
            if (k == 0) {
                double s = 0;
                for (int j = 0; j < length; j++) {
                    s += values[j];
                }
                t.firstMean = length == 0 ? 0 : s / length;
            }
        }

        /** A trade whose row failed (no values): it still belongs to its set (counted, flagged by the caller). */
        public void failed(String trade, String nettingSet, String[] cols, String maturity, double notional) {
            String set = nettingSet == null || nettingSet.isBlank() ? "TRD~" + trade : nettingSet.trim();
            TradeRow t = tradeRows.computeIfAbsent(trade, x -> new TradeRow());
            if (t.set == null) {
                t.set = set;
                t.cols = cols.clone();
                t.maturity = maturity;
                t.notional = notional;
            }
            setCols.putIfAbsent(set, new String[] {cols[0], cols[1]});
            if (!this.values.containsKey(set)) {
                bytes += (long) grid.size() * paths * Double.BYTES;
                this.values.put(set, new double[grid.size() * paths]);
            }
        }

        public int trades() {
            return tradeRows.size();
        }

        public int sets() {
            return values.size();
        }

        /** Builds the date on the heap (float64, or float32 rows when asked). */
        public ExposureBook build(Reference ref, String digest, Map<String, Object> intake) throws IOException {
            List<String> setIds = new ArrayList<>(values.keySet());
            Map<String, List<String>> members = new HashMap<>();
            tradeRows.forEach((id, t) -> members.computeIfAbsent(t.set, x -> new ArrayList<>()).add(id));
            List<SetInfo> setInfos = new ArrayList<>();
            List<TradeInfo> tradeInfos = new ArrayList<>();
            List<double[][]> rows = new ArrayList<>();
            int p = paths;
            for (int s = 0; s < setIds.size(); s++) {
                String id = setIds.get(s);
                List<String> ts = members.getOrDefault(id, new ArrayList<>());
                Collections.sort(ts);
                int from = tradeInfos.size();
                double v0 = 0;
                double life = 0;
                for (String tid : ts) {
                    TradeRow t = tradeRows.get(tid);
                    double m0 = ref.mtm0(tid);
                    if (Double.isNaN(m0)) {
                        m0 = Double.isNaN(t.firstMean) ? 0 : t.firstMean;
                    }
                    double tl = lifeOf(t);
                    life = Math.max(life, tl);
                    v0 += m0;
                    tradeInfos.add(new TradeInfo(tid, s, t.cols[0], t.cols[1], t.cols[2], t.cols[3], t.cols[4], t.cols[5], t.cols[6], t.maturity,
                            t.notional, m0, tl, attributes(t.cols)));
                }
                CsaTerms csa = id.startsWith("TRD~") ? CsaTerms.NONE : ref.terms(id);
                List<String> flags = new ArrayList<>(ref.flags(id));
                if (id.startsWith("TRD~")) {
                    flags.add("standalone");
                }
                String[] sc = setCols.getOrDefault(id, new String[2]);
                setInfos.add(new SetInfo(id, sc[0], sc[1], csa == null ? CsaTerms.NONE : csa, v0, from, tradeInfos.size(), life, List.copyOf(flags)));
                double[] vv = values.get(id);
                double[][] enc = ExposureMath.exposure(vv, grid, p, csa == null ? CsaTerms.NONE : csa, model);
                rows.add(new double[][] {vv, enc[0], enc[1]});
            }
            int g = grid.size();
            int gp = grid.primaryCount();
            if (float32) {
                Floats fv = new Floats(setIds.size() * g, p);
                Floats fe = new Floats(setIds.size() * gp, p);
                Floats fn = new Floats(setIds.size() * gp, p);
                for (int s = 0; s < rows.size(); s++) {
                    fv.put(s * g, rows.get(s)[0]);
                    fe.put(s * gp, rows.get(s)[1]);
                    fn.put(s * gp, rows.get(s)[2]);
                }
                return new ExposureBook(grid, p, runId, batchId, run, setInfos, tradeInfos, fv, fe, fn, model, "heap-float32", intake);
            }
            Dense dv = new Dense(setIds.size() * g, p);
            Dense de = new Dense(setIds.size() * gp, p);
            Dense dn = new Dense(setIds.size() * gp, p);
            for (int s = 0; s < rows.size(); s++) {
                dv.put(s * g, rows.get(s)[0]);
                de.put(s * gp, rows.get(s)[1]);
                dn.put(s * gp, rows.get(s)[2]);
            }
            return new ExposureBook(grid, p, runId, batchId, run, setInfos, tradeInfos, dv, de, dn, model, "heap", intake);
        }

        private double lifeOf(TradeRow t) {
            if (t.maturity != null && t.maturity.length() >= 10) {
                try {
                    return Math.max(0, ChronoUnit.DAYS.between(grid.businessDate(), LocalDate.parse(t.maturity.substring(0, 10))) / 365.0);
                } catch (java.time.format.DateTimeParseException ex) {
                    // the last grid date with a row instead
                }
            }
            return t.lastIndex < 0 ? 0 : grid.time(t.lastIndex);
        }
    }

    /** Rows of one width in float64 on the heap. */
    static final class Dense implements Vectors {
        private final double[] data;
        private final int rows;
        private final int width;

        Dense(int rows, int width) {
            this.rows = rows;
            this.width = width;
            this.data = new double[rows * width];
        }

        void put(int firstRow, double[] values) {
            System.arraycopy(values, 0, data, firstRow * width, values.length);
        }

        @Override
        public int width() {
            return width;
        }

        @Override
        public int rows() {
            return rows;
        }

        @Override
        public int chunkCount() {
            return 1;
        }

        @Override
        public long bytes() {
            return (long) data.length * Double.BYTES;
        }

        @Override
        public double value(int row, int j) {
            return data[row * width + j];
        }

        @Override
        public void copy(int row, double[] out) {
            System.arraycopy(data, row * width, out, 0, width);
        }

        @Override
        public void addInto(double[] acc, int row) {
            addRangeInto(acc, row, row + 1);
        }

        @Override
        public void addRangeInto(double[] acc, int from, int to) {
            for (int r = from; r < to; r++) {
                int off = r * width;
                for (int j = 0; j < width; j++) {
                    acc[j] += data[off + j];
                }
            }
        }
    }

    /**
     * Rows of one width in float32 on the heap, read as a mapped float32 matrix's rows are read: each value widened, a row copied as
     * zero plus the row, sums in float64 in row order.
     */
    static final class Floats implements Vectors {
        private final float[] data;
        private final int rows;
        private final int width;

        Floats(int rows, int width) {
            this.rows = rows;
            this.width = width;
            this.data = new float[rows * width];
        }

        void put(int firstRow, double[] values) {
            int off = firstRow * width;
            for (int i = 0; i < values.length; i++) {
                data[off + i] = (float) values[i];
            }
        }

        @Override
        public int width() {
            return width;
        }

        @Override
        public int rows() {
            return rows;
        }

        @Override
        public int chunkCount() {
            return 1;
        }

        @Override
        public long bytes() {
            return (long) data.length * Float.BYTES;
        }

        @Override
        public double value(int row, int j) {
            return data[row * width + j];
        }

        @Override
        public void copy(int row, double[] out) {
            java.util.Arrays.fill(out, 0, width, 0.0);
            addInto(out, row);
        }

        @Override
        public void addInto(double[] acc, int row) {
            addRangeInto(acc, row, row + 1);
        }

        @Override
        public void addRangeInto(double[] acc, int from, int to) {
            for (int r = from; r < to; r++) {
                int off = r * width;
                for (int j = 0; j < width; j++) {
                    acc[j] += data[off + j];
                }
            }
        }
    }

    /**
     * A date from its parts: the skeleton (grid, sets, trades) and the three matrices read where another owner keeps them (an engine's
     * kept image: the host maps it). The rows are read as given; {@code tier} names where they are.
     */
    public static ExposureBook of(ExposureGrid grid, int paths, String runId, String batchId, List<SetInfo> sets, List<TradeInfo> trades, Vectors v,
            Vectors e, Vectors n, ExposureMath.Model model, String tier) {
        return of(grid, paths, runId, batchId, sets, trades, v, e, n, model, tier, Map.of());
    }

    /** The same, with what its load counted ({@link #intake}). */
    public static ExposureBook of(ExposureGrid grid, int paths, String runId, String batchId, List<SetInfo> sets, List<TradeInfo> trades, Vectors v,
            Vectors e, Vectors n, ExposureMath.Model model, String tier, Map<String, Object> intake) {
        return new ExposureBook(grid, paths, runId, batchId, Map.of(), sets, trades, v, e, n, model, tier, intake);
    }

    /** The value rows ({@code set * G + k}, P wide), as kept. */
    public Vectors valueRows() {
        return v;
    }

    /** The exposure rows under the default model ({@code set * G_primary + i}), as kept. */
    public Vectors exposureRows() {
        return e;
    }

    /** The negative exposure rows ({@code set * G_primary + i}), as kept. */
    public Vectors negativeRows() {
        return n;
    }
}
