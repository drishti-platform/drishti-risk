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
package com.ash.drishtiplatform.risk.market.calc;

import com.ash.drishtiplatform.quant.var.VarMath;
import com.ash.drishtiplatform.risk.kernel.scope.HierarchySpec;
import com.ash.drishtiplatform.risk.kernel.scope.IdIndex;

import com.ash.drishtiplatform.risk.kernel.vector.MappedMatrix;
import com.ash.drishtiplatform.risk.kernel.vector.OrdinalSet;
import com.ash.drishtiplatform.risk.kernel.vector.MultiSums;
import com.ash.drishtiplatform.risk.kernel.vector.ParallelSums;
import com.ash.drishtiplatform.risk.kernel.vector.RowStore;
import com.ash.drishtiplatform.risk.kernel.vector.VectorStore;
import com.ash.drishtiplatform.risk.kernel.vector.Vectors;
import java.nio.file.Path;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * One business date of the VaR engine in memory (VAR_GUIDE.md section 25): every trade's P&amp;L vector in a
 * {@link VectorStore}, ordered by the primary hierarchy (legal entity, desk, book, position, trade) so a book and a position are each
 * one run of ordinals; the trades' and the positions' attributes column by column; the hierarchies' nodes with their members; the
 * node aggregates (every book's and node's vector, summed once when the date is loaded). Positions are derived here from the trades'
 * {@code POSITION_ID} (set by the loader from the configured rules, {@link PositionRules}): each is one run of the sorted trades.
 *
 * <p>The vector grain is the trade: a position's vector is the sum of its trades' (a run of ordinals), so a trade, a position, a book
 * and any basket of trades or positions are all exact, and a long and a short in one position net in the sum. Immutable once built,
 * except the cache of position vectors; any number of requests read it at once.
 *
 * <p>The vectors are float64 {@code double[]} chunks on the heap, or the rows of a host's kept image (the hot layout of
 * {@link VarHotFile}: float32 position rows in hierarchy order, the trades of positions of several trades, the aggregates in float64),
 * read in place; a node's figures come from its float64 aggregate, so they are the lake's. An engine maps no file itself.
 */
public final class VarBook {

    /** The trades' text columns the engine keeps (from the pnl-vector rows), in this order. */
    public static final List<String> TRADE_TEXTS = List.of("POSITION_ID", "LEGAL_ENTITY", "DIVISION", "DESK", "TT_BOOK", "PORTFOLIO",
            "PRODUCT_GROUP", "PRODUCT_TYPE", "CURRENCY", "COUNTERPARTY", "DIRECTION", "INSTRUMENT_ID", "SECURITY_ID", "INSTRUMENT", "STRATEGY",
            "TAGS", "POSITION_RULE", "PV_CURRENCY");
    public static final List<String> TRADE_NUMBERS = List.of("QUANTITY", "PV");
    /**
     * The {@code POSITION_RULE} of a supplied position: a record at position grain (VAR_GUIDE.md section 15.13), held as one row whose id
     * is its {@code POSITION_ID}, never derived from trades; it has no trades of its own in the engine.
     */
    public static final String SUPPLIED = "supplied";

    /** True when the row at {@code ordinal} is a supplied position (a record at position grain), not a trade. */
    public boolean supplied(int ordinal) {
        return ordinal >= 0 && SUPPLIED.equals(trades().text("POSITION_RULE", ordinal));
    }
    /**
     * The positions' columns, derived from their trades when the date is built (VAR_GUIDE.md section 15.6): the first trade's instrument,
     * hierarchy, product and rule; the direction of the net quantity; the counterparty when every trade has the same one; the tags of
     * every trade; and the sums (signed quantity, market value from the trades' PV, notional as the gross quantity, trade counts).
     */
    public static final List<String> POSITION_TEXTS = List.of("INSTRUMENT_ID", "INSTRUMENT", "DIRECTION", "LEGAL_ENTITY", "DIVISION", "DESK",
            "TT_BOOK", "PORTFOLIO", "PRODUCT_GROUP", "PRODUCT_TYPE", "CURRENCY", "COUNTERPARTY", "STRATEGY", "TAGS", "STATUS", "SECURITY_ID",
            "POSITION_RULE", "POSITION_TYPE");
    public static final List<String> POSITION_NUMBERS = List.of("QUANTITY", "MARKET_VALUE", "NOTIONAL", "TRADE_COUNT", "LONG_TRADES",
            "SHORT_TRADES");

    /** A node of a hierarchy: its books and its members (the union of its books' runs). */
    public record Node(String id, String hierarchy, String level, String name, String parent, List<String> children, List<String> books,
            double limit, OrdinalSet members) {}

    /** The same trade id twice on one date: the date is refused whole (VAR_GUIDE.md section 20.3). */
    public static final class DuplicateTrade extends IllegalStateException {
        private final String tradeId;

        public DuplicateTrade(String tradeId) {
            super("the trade " + tradeId + " has two P&L vectors on one business date: one row per trade, date and scenario set");
            this.tradeId = tradeId;
        }

        public String tradeId() {
            return tradeId;
        }
    }

    private final LocalDate businessDate;
    private final String scenarioSet;
    private final List<LocalDate> scenarioDates;
    private final Vectors store;
    private final String[] tradeIds;
    /**
     * The ids' indexes (2.9.7, D2: sorted, 4 bytes an id, instead of hash maps of boxed ordinals), each made at its first look-up: a book that is
     * only built and written, or asked for its nodes, sorts no id.
     */
    private final Lookup tradeOrdinal;
    private final Columns trades;
    private final int[] positionOf;
    private final String[] positionIds;
    private final int[] posFrom;
    private final int[] posTo;
    private final Lookup positionIndex;
    private final Columns positions;
    private final Map<String, Node> nodes;
    private final Map<String, int[]> bookRange;
    private final Map<String, double[]> aggregates;
    private final Lookup tradeUpper;
    private final Lookup positionUpper;
    private final int failed;
    private final long loadMillis;
    /**
     * The heap tier's position vectors, summed once and kept (2.9.7: within {@link #positionCacheBytes()} a date; before, every position
     * ever asked stayed, up to positions x N x 8 bytes). Past the limit a vector is summed on each ask, not kept.
     */
    private final Map<Integer, double[]> positionCache = new ConcurrentHashMap<>();
    private final java.util.concurrent.atomic.AtomicLong positionCached = new java.util.concurrent.atomic.AtomicLong();
    private volatile long positionCacheLimit;

    /** The most bytes one date's heap-tier position vectors may keep (the host sets it from the budget it gave: none until it does, so a book never sizes itself from the heap; the engine sets none: the budget holds the skeleton, vectors are summed on each ask). */
    public void positionCacheBytes(long bytes) {
        positionCacheLimit = Math.max(0, bytes);
    }

    /** The room the position cache grows by when its granter gives it (one budget reservation per step, never per vector). */
    public static final long POSITION_CACHE_STEP = 1L << 20;
    /** Guards the cache's limit and contents together (never held while the granter runs: it may ask other books to give room back). */
    private final Object positionLock = new Object();
    /** Who grants the position cache its room (the engine's memory budget, design S2); null: only {@link #positionCacheBytes(long)}. */
    private volatile java.util.function.LongPredicate positionGrant;
    /** The granter refused once: no more asking until the cache is dropped (a trim), so a full budget is not asked at every vector. */
    private volatile boolean positionRefused;

    /**
     * The position cache's room comes from {@code grant} (heap review item 2): when a vector would pass the limit, the book asks it for
     * {@link #POSITION_CACHE_STEP} (or the vector's bytes, when more) and grows its limit by what it gave; a refusal leaves the vector
     * summed on each ask. The cache's bytes are in {@link #heapBytes()}.
     */
    public void positionCacheGrant(java.util.function.LongPredicate grant) {
        positionGrant = grant;
    }

    /**
     * Drops the position cache (warm state: summed again when asked) and answers the room it had been granted, for the granter to take
     * back; the limit is 0 again and the granter may be asked anew. Safe beside asks: a vector already handed out stays its caller's.
     */
    public long dropPositionCache() {
        synchronized (positionLock) {
            long granted = positionCacheLimit;
            positionCache.clear();
            positionCached.set(0);
            positionCacheLimit = 0;
            positionRefused = false;
            return granted;
        }
    }

    public long positionCacheBytes() {
        return positionCacheLimit;
    }

    /** The bytes of position vectors this date keeps now (Admin, tests). */
    public long positionCached() {
        return positionCached.get();
    }
    private final CurrencyTotals totals;
    /** The morning book this one layers an intraday batch on (VAR_GUIDE.md section 8.4), or this book itself. */
    private final VarBook morning;
    /** The intraday layer, or null (a morning book). */
    private final VarIntraday layer;
    /** The cell columns (VAR_GUIDE.md section 25, {@link Cells}): empty when the date has no column hierarchy (the book is the unit). */
    private final List<String> cellColumns;
    /** Positions split at a cell's edge (decision D4), counted. */
    private final int splitPositions;

    /** An id index made once, at the first look-up that needs it. */
    private static final class Lookup {
        private final java.util.function.Supplier<IdIndex> make;
        private volatile IdIndex made;

        Lookup(java.util.function.Supplier<IdIndex> make) {
            this.make = make;
        }

        int get(String id) {
            IdIndex i = made;
            if (i == null) {
                synchronized (this) {
                    i = made;
                    if (i == null) {
                        i = make.get();
                        made = i;
                    }
                }
            }
            return i.get(id);
        }
    }

    VarBook(LocalDate businessDate, String scenarioSet, List<LocalDate> scenarioDates, Vectors store, String[] tradeIds, Columns trades,
            int[] positionOf, String[] positionIds, int[] posFrom, int[] posTo, Columns positions, Map<String, Node> nodes,
            Map<String, int[]> bookRange, Map<String, double[]> aggregates, int failed, long loadMillis, CurrencyTotals totals,
            List<String> cellColumns, int splitPositions) {
        this(businessDate, scenarioSet, scenarioDates, store, tradeIds, trades, positionOf, positionIds, posFrom, posTo, positions, nodes, bookRange,
                aggregates, failed, loadMillis, totals, null, null, cellColumns, splitPositions);
    }

    /** A book with an intraday layer over {@code morning} ({@link VarIntraday}): its cancelled trades are in no index. */
    VarBook(LocalDate businessDate, String scenarioSet, List<LocalDate> scenarioDates, Vectors store, String[] tradeIds, Columns trades,
            int[] positionOf, String[] positionIds, int[] posFrom, int[] posTo, Columns positions, Map<String, Node> nodes,
            Map<String, int[]> bookRange, Map<String, double[]> aggregates, int failed, long loadMillis, CurrencyTotals totals,
            VarBook morning, VarIntraday layer, List<String> cellColumns, int splitPositions) {
        this.cellColumns = cellColumns == null ? List.of() : List.copyOf(cellColumns);
        this.splitPositions = splitPositions;
        this.totals = totals;
        this.morning = morning == null ? this : morning;
        this.layer = layer;
        this.businessDate = businessDate;
        this.scenarioSet = scenarioSet;
        this.scenarioDates = List.copyOf(scenarioDates);
        this.store = store;
        this.tradeIds = tradeIds;
        this.tradeOrdinal = new Lookup(() -> IdIndex.exact(tradeIds, layer == null ? null : layer.cancelledSet()));
        this.trades = trades;
        this.positionOf = positionOf;
        this.positionIds = positionIds;
        this.posFrom = posFrom;
        this.posTo = posTo;
        this.positionIndex = new Lookup(() -> IdIndex.exact(positionIds, null));
        this.positions = positions;
        this.nodes = nodes;
        this.bookRange = bookRange;
        this.aggregates = aggregates;
        this.tradeUpper = new Lookup(() -> IdIndex.upper(tradeIds, layer == null ? null : layer.cancelledSet()));
        this.positionUpper = new Lookup(() -> IdIndex.upper(positionIds, null));
        this.failed = failed;
        this.loadMillis = loadMillis;
    }

    public LocalDate businessDate() {
        return businessDate;
    }

    /** The cell columns ({@link Cells}): every level column of the column hierarchies but the book; empty when there are none. */
    public List<String> cellColumns() {
        return cellColumns;
    }

    /** The positions whose trades sat in two cells and were split, one part per cell ({@code <position>@<values>}). */
    public int splitPositions() {
        return splitPositions;
    }

    /**
     * The cell a trade with these texts (in {@link #trades()}' text column order) is in, or its book when the date has no cells; null
     * without a book.
     */
    public String cellOf(String[] texts) {
        String book = texts[TRADE_TEXTS.indexOf("TT_BOOK")];
        if (book == null || cellColumns.isEmpty()) {
            return book;
        }
        List<String> cols = trades.textColumns();
        List<String> values = new ArrayList<>(cellColumns.size());
        for (String c : cellColumns) {
            int i = cols.indexOf(c);
            values.add(i < 0 || i >= texts.length ? null : texts[i]);
        }
        return Cells.name(book, values);
    }

    /**
     * The id of the position a trade with these texts belongs to: its {@code POSITION_ID}, or the part of it in the trade's cell when the
     * position was split (decision D4).
     */
    public String positionIdFor(String pid, String[] texts) {
        if (cellColumns.isEmpty() || pid == null || positionIndex(pid) >= 0) {
            return pid;
        }
        List<String> cols = trades.textColumns();
        List<String> values = new ArrayList<>(cellColumns.size());
        for (String c : cellColumns) {
            int i = cols.indexOf(c);
            values.add(i < 0 || i >= texts.length ? null : texts[i]);
        }
        String part = pid + "@" + Cells.suffix(cellColumns, values);
        return positionIndex(part) >= 0 ? part : pid;
    }

    /** The hierarchies the date has (their roots' hierarchy ids, in order). */
    public List<String> hierarchies() {
        return nodes.values().stream().filter(n -> n.parent() == null).map(Node::hierarchy).distinct().toList();
    }

    /**
     * Every node's per-trade-currency totals (VAR_GUIDE.md section 15.11): built with a USD book whose builder was given the date's FX
     * ({@link Builder#currencyRates}); null for a book built without (one in another reporting currency).
     */
    public CurrencyTotals currencyTotals() {
        return totals;
    }

    /** The morning book: this one without its intraday layer (the official captures read it, VAR_GUIDE.md section 8.4). */
    public VarBook morning() {
        return morning;
    }

    /** The intraday layer on the morning book, or null. */
    public VarIntraday intraday() {
        return layer;
    }

    // the arrays an intraday layer copies and extends (VarIntraday), never changed in place
    String[] tradeIdsArray() {
        return tradeIds;
    }

    int[] positionOfArray() {
        return positionOf;
    }

    String[] positionIdsArray() {
        return positionIds;
    }

    int[] posFromArray() {
        return posFrom;
    }

    int[] posToArray() {
        return posTo;
    }

    Map<String, int[]> bookRanges() {
        return bookRange;
    }

    /** The aggregates the plan reads (a morning book's: as loaded). */
    Map<String, double[]> morningAggregates() {
        return aggregates;
    }

    double[] morningAggregate(String key) {
        return aggregates.get(key);
    }

    /** True when trade {@code o} was cancelled by an intraday batch (its P&amp;L removed; it is in no scope). */
    public boolean cancelled(int o) {
        return layer != null && layer.cancelled(o);
    }

    public String scenarioSet() {
        return scenarioSet;
    }

    public List<LocalDate> scenarioDates() {
        return scenarioDates;
    }

    /** The trades' vectors (heap rows, or the hot file's rows served position by position). */
    public Vectors store() {
        return store;
    }

    /**
     * This book with its rows as the mapped tier keeps them (R2_CUT_PLAN MC-12): every position one float32 row, the float64 sum of its
     * trades' rows in ordinal order converted once ({@link VarHotFile}'s PMAT), the trades of positions of several trades their own float32
     * rows (TMAT), served through {@link com.ash.drishtiplatform.risk.kernel.vector.GroupedVectors} exactly as a hot file's book serves them; the
     * aggregates, columns, links and currency totals unchanged (float64, from the rows as delivered). Every sum then reads float32 rows
     * into float64 accumulators in the order the mapped tier's book reads them: a host on the mapped tier and the engine agree to the bit.
     * A book already mapped, put together from shards or with an intraday layer is returned as it is.
     */
    public VarBook withFloat32Rows() {
        if (layer != null || sharded() || store instanceof com.ash.drishtiplatform.risk.kernel.vector.GroupedVectors) {
            return this;
        }
        int n = store.width();
        int p = positionIds.length;
        int t = tradeIds.length;
        int[] memberRow = new int[t];
        int q = 0;
        for (int k = 0; k < p; k++) {
            boolean several = posTo[k] - posFrom[k] > 1;
            for (int o = posFrom[k]; o < posTo[k]; o++) {
                memberRow[o] = several ? q++ : -1;
            }
        }
        int[] tradeOfRow = new int[q];
        for (int o = 0; o < t; o++) {
            if (memberRow[o] >= 0) {
                tradeOfRow[memberRow[o]] = o;
            }
        }
        Path name = Path.of(businessDate + "-" + scenarioSet.replace('/', '-') + ".rows");
        double[] scratch = new double[n];
        MappedMatrix pm = MappedMatrix.held(name, p, n, MappedMatrix.Type.FLOAT32, (b, k) -> {
            java.util.Arrays.fill(scratch, 0.0);
            store.addRangeInto(scratch, posFrom[k], posTo[k]);
            for (int j = 0; j < n; j++) {
                b.putFloat((float) scratch[j]);
            }
        });
        MappedMatrix tm = q == 0 ? null : MappedMatrix.held(name, q, n, MappedMatrix.Type.FLOAT32, (b, r) -> {
            store.copy(tradeOfRow[r], scratch);
            for (int j = 0; j < n; j++) {
                b.putFloat((float) scratch[j]);
            }
        });
        Vectors rows = new com.ash.drishtiplatform.risk.kernel.vector.GroupedVectors(pm, tm, positionOf, posFrom, posTo, memberRow);
        return new VarBook(businessDate, scenarioSet, scenarioDates, rows, tradeIds, trades, positionOf, positionIds, posFrom, posTo,
                positions, nodes, bookRange, aggregates, failed, loadMillis, totals, cellColumns, splitPositions).leaving(leftOut);
    }

    /** {@code heap} or {@code sharded} (a date put together from its shards, DATA_ARCHITECTURE.md#13-var-sharding-how-it-is-built). */
    public String tier() {
        return sharded() ? "sharded" : "heap";
    }

    /** Bytes of vectors the date holds: float64 rows on the heap, or the hot file's float32 matrices (mapped, resident when used). */
    public long vectorBytes() {
        return store.bytes();
    }

    /** Bytes the aggregates take on the heap (float64, one row per book and node; none when they are read from the hot file). */
    public long aggregateBytes() {
        if (aggregates instanceof MappedAggregates) {
            return 0;
        }
        if (aggregates instanceof MappedAggregates.Overlay o) {
            return o.heapBytes(store.width());
        }
        return (long) aggregates.size() * store.width() * Double.BYTES;
    }

    /** True when the aggregates are read from the hot file's mapping, not kept on the heap. */
    public boolean aggregatesMapped() {
        return aggregates instanceof MappedAggregates || aggregates instanceof MappedAggregates.Overlay;
    }

    private volatile long heapBytes = -1;

    /**
     * The heap bytes this book holds (VAR_GUIDE.md section 27.1, measured from what it holds, once): the nodes (their member runs or
     * bitmaps, names and book lists), the aggregates and currency totals, the trade and position columns, the ids and their indexes, the
     * runs, and, on the heap tier, the vectors. A mapped book's rows are not on the heap (they are its hot file's pages). An intraday layer
     * counts what it holds of its own, and shares the rest with its morning book.
     */
    public long heapBytes() {
        long h = heapBytes;
        if (h >= 0) {
            return h + positionCached.get();
        }
        long b = 512;
        for (Node n : nodes.values()) {
            b += 200 + 2L * (n.id().length() + String.valueOf(n.name()).length()) + 8L * n.books().size() + n.members().heapBytes();
        }
        b += (long) bookRange.size() * 112;
        b += aggregates instanceof MappedAggregates m ? m.heapBytes()
                : aggregates instanceof MappedAggregates.Overlay o ? o.heapBytes(store.width()) : (long) aggregates.size() * (96 + 8L * store.width());
        b += totals == null ? 0 : totals.heapBytes();
        b += trades.heapBytes() + positions.heapBytes();
        b += strings(tradeIds) + strings(positionIds);
        b += 4L * positionOf.length + 4L * posFrom.length + 4L * posTo.length;
        b += 8L * (tradeIds.length + positionIds.length);                 // the exact and any-case indexes, 4 bytes an id each
        b += store.bytes();
        heapBytes = b;
        return b + positionCached.get();
    }

    private static long strings(String[] ids) {
        long b = 16 + 4L * ids.length;
        for (String s : ids) {
            b += s == null ? 0 : 56 + s.length();
        }
        return b;
    }

    /** Releases what the date holds outside the heap: nothing, an engine's rows are the host's image (its lease), or on the heap. */
    public void close() {
        // nothing to release
    }

    public int width() {
        return store.width();
    }

    public int tradeCount() {
        return tradeIds.length;
    }

    public int positionCount() {
        return positionIds.length;
    }

    /**
     * A row of the date that could not be used: in no figure, counted and named.
     *
     * @param input the input it came in
     * @param row its key, or null
     * @param trade its trade (or supplied position), or null
     * @param why what it has and what is needed, in words
     */
    public record LeftOut(String input, String row, String trade, String why) {}

    private List<LeftOut> leftOut = List.of();

    /** The rows left out because they cannot be used, by their keys. */
    public List<LeftOut> leftOut() {
        return leftOut;
    }

    VarBook leaving(List<LeftOut> rows) {
        this.leftOut = List.copyOf(rows);
        return this;
    }

    /** Trades the batch has no vector for (counted and shown, never taken as zero). */
    public int failed() {
        return failed;
    }

    public long loadMillis() {
        return loadMillis;
    }


    public String tradeId(int ordinal) {
        return tradeIds[ordinal];
    }

    /** The ordinal of a trade, -1 when the date has no vector for it. */
    public int tradeOrdinal(String id) {
        return tradeOrdinal.get(id);
    }

    /**
     * The ordinal of a trade written in any case: the id as written when the date has it, else the one id equal to it ignoring case
     * (a booking system's ids are text and may be lower case; the scope keeps what was typed). -1 when none, or when two ids differ
     * only in case.
     */
    public int tradeOrdinalAnyCase(String id) {
        int o = tradeOrdinal(id);
        return o >= 0 ? o : tradeUpper.get(id);
    }

    /** A position's index written in any case, as {@link #tradeOrdinalAnyCase}. */
    public int positionIndexAnyCase(String id) {
        int p = positionIndex(id);
        return p >= 0 ? p : positionUpper.get(id);
    }

    /** The trades whose text column {@code column} holds one of {@code values}, compared ignoring case: a scope by a trade attribute. */
    public OrdinalSet tradesWhere(String column, java.util.Collection<String> values) {
        String[] dict = trades.dictionary(column);
        boolean[] wanted = new boolean[dict.length];
        boolean any = false;
        for (int c = 0; c < dict.length; c++) {
            for (String v : values) {
                if (dict[c].equalsIgnoreCase(v)) {
                    wanted[c] = true;
                    any = true;
                }
            }
        }
        OrdinalSet.Builder b = new OrdinalSet.Builder();
        if (any) {
            for (int o = 0; o < tradeIds.length; o++) {
                int code = trades.code(column, o);
                if (code >= 0 && wanted[code] && !cancelled(o)) {
                    b.add(o);
                }
            }
        }
        return b.build();
    }

    public Columns trades() {
        return trades;
    }

    /** The position index of a trade's ordinal. */
    public int positionOf(int ordinal) {
        return positionOf[ordinal];
    }

    public String positionId(int index) {
        return positionIds[index];
    }

    public int positionIndex(String id) {
        return positionIndex.get(id);
    }

    /** A position's trades: the run {@code [from, to)} of ordinals. */
    public int positionFrom(int index) {
        return posFrom[index];
    }

    public int positionTo(int index) {
        return posTo[index];
    }

    public OrdinalSet positionMembers(int index) {
        OrdinalSet m = OrdinalSet.range(posFrom[index], posTo[index]);
        return layer == null ? m : layer.members(index, m);
    }

    /*
     * The same members walked as the position's run (and an intraday layer's added trades) alone, with nothing as wide as the date made
     * (VAR_GUIDE.md section 27a): the cost of a position is its own trades, whatever the date's size. The answers are those of
     * positionMembers, member for member, in the same order.
     */

    /** A position's members one by one, in ascending order (those of {@link #positionMembers(int)}). */
    public void forEachPositionMember(int index, java.util.function.IntConsumer f) {
        if (layer == null) {
            for (int o = posFrom[index], to = posTo[index]; o < to; o++) {
                f.accept(o);
            }
        } else {
            layer.forEachMember(index, posFrom[index], posTo[index], f);
        }
    }

    /** A position's members as runs of consecutive ordinals, in order (those of {@code positionMembers(index).forEachRun}). */
    public void forEachPositionRun(int index, OrdinalSet.RunConsumer f) {
        if (layer == null) {
            if (posTo[index] > posFrom[index]) {
                f.run(posFrom[index], posTo[index]);
            }
            return;
        }
        int[] run = {-1, -1};
        layer.forEachMember(index, posFrom[index], posTo[index], o -> {
            if (o == run[1]) {
                run[1]++;
            } else {
                if (run[0] >= 0) {
                    f.run(run[0], run[1]);
                }
                run[0] = o;
                run[1] = o + 1;
            }
        });
        if (run[0] >= 0) {
            f.run(run[0], run[1]);
        }
    }

    /** A position's members that are in {@code set}, one by one, in ascending order ({@code positionMembers(index).and(set).forEach}). */
    public void forEachPositionMemberIn(int index, OrdinalSet set, java.util.function.IntConsumer f) {
        if (layer == null) {
            set.forEachRunIn(posFrom[index], posTo[index], (a, b) -> {
                for (int o = a; o < b; o++) {
                    f.accept(o);
                }
            });
        } else {
            layer.forEachMember(index, posFrom[index], posTo[index], o -> {
                if (set.contains(o)) {
                    f.accept(o);
                }
            });
        }
    }

    /** True when every member of the position is in {@code set} ({@code set.containsAll(positionMembers(index))}). */
    public boolean positionWithin(int index, OrdinalSet set) {
        if (layer == null) {
            return set.coversRange(posFrom[index], posTo[index]);
        }
        boolean[] all = {true};
        layer.forEachMember(index, posFrom[index], posTo[index], o -> all[0] &= set.contains(o));
        return all[0];
    }

    /** How many members the position has ({@code positionMembers(index).size()}). */
    public int positionMemberCount(int index) {
        if (layer == null) {
            return Math.max(0, posTo[index] - posFrom[index]);
        }
        int[] n = {0};
        layer.forEachMember(index, posFrom[index], posTo[index], o -> n[0]++);
        return n[0];
    }

    /** How many of the position's members are in {@code set} ({@code positionMembers(index).and(set).size()}). */
    public int positionMemberCountIn(int index, OrdinalSet set) {
        if (layer == null) {
            return set.countIn(posFrom[index], posTo[index]);
        }
        int[] n = {0};
        forEachPositionMemberIn(index, set, o -> n[0]++);
        return n[0];
    }

    public Columns positions() {
        return positions;
    }

    /**
     * A position's vector: the sum of its trades' (on the heap: cached, a few thousand values per position at most; mapped: its float32
     * row of the hot file, read when asked).
     */
    public double[] positionVector(int index) {
        if (layer != null) {
            double[] acc = new double[store.width()];
            forEachPositionRun(index, (f, t) -> store.addRangeInto(acc, f, t));
            return acc;
        }
        double[] held = positionCache.get(index);
        if (held != null) {
            return held;
        }
        double[] acc = new double[store.width()];
        store.addRangeInto(acc, posFrom[index], posTo[index]);
        long bytes = 16L + 8L * acc.length;
        java.util.function.LongPredicate grant = positionGrant;
        if (positionCached.get() + bytes > positionCacheLimit && grant != null && !positionRefused) {
            long step = Math.max(bytes, POSITION_CACHE_STEP);
            if (grant.test(step)) {                                     // outside the lock: the granter may ask other books for room
                synchronized (positionLock) {
                    positionCacheLimit += step;
                }
            } else {
                positionRefused = true;
            }
        }
        synchronized (positionLock) {
            if (positionCached.get() + bytes > positionCacheLimit) {
                return acc;                                             // over the limit: summed on each ask, not kept
            }
            double[] raced = positionCache.putIfAbsent(index, acc);
            if (raced != null) {
                return raced;
            }
            positionCached.addAndGet(bytes);
            return acc;
        }
    }

    /**
     * The store's runs {@link #positionVector} reads for position {@code index} when asked now, in order (none: kept from an earlier ask,
     * or read from the hot file's position rows).
     */
    public void forEachPositionRead(int index, OrdinalSet.RunConsumer f) {
        if (layer != null) {
            forEachPositionRun(index, f);
        } else if (!positionCache.containsKey(index) && posTo[index] > posFrom[index]) {
            f.run(posFrom[index], posTo[index]);
        }
    }

    /** A trade's vector (a copy). */
    public double[] tradeVector(int ordinal) {
        double[] v = new double[store.width()];
        store.copy(ordinal, v);
        return v;
    }

    public Map<String, Node> nodes() {
        return nodes;
    }

    public Node node(String id) {
        return nodes.get(id);
    }

    /** A book's run of ordinals ({@code [from, to)}), or null for a book with no trade valued. */
    public int[] bookRange(String book) {
        return bookRange.get(book);
    }

    /** The positions of a book, in order. */
    public List<Integer> positionsOfBook(String book) {
        int[] r = bookRange.get(book);
        List<Integer> out = new ArrayList<>();
        if (layer != null) {
            out.addAll(layer.positionsOfBook(book, r));
            return out;
        }
        if (r == null) {
            return out;
        }
        int last = -1;
        for (int o = r[0]; o < r[1]; o++) {
            int p = positionOf[o];
            if (p != last) {
                out.add(p);
                last = p;
            }
        }
        return out;
    }

    /** A node's vector (summed when the date was loaded); a book's too, under its node id or its book name. */
    public double[] aggregate(String nodeOrBook) {
        double[] a = aggregates.get(nodeOrBook);
        return layer == null || a == null ? a : layer.withAdded(nodeOrBook, a);
    }

    /** The root the planner walks: MGMT's (book-based, the widest aggregates), else the first hierarchy's. */
    private Node primaryRoot() {
        Node r = root("MGMT");
        if (r != null) {
            return r;
        }
        return nodes.values().stream().filter(n -> n.parent() == null).findFirst().orElse(null);
    }

    /** The root of a hierarchy ({@code MGMT~BANK}), or null. */
    public Node root(String hierarchy) {
        return nodes.values().stream().filter(n -> n.hierarchy().equals(hierarchy) && n.parent() == null).findFirst().orElse(null);
    }

    /** Every ordinal of the date. */
    public OrdinalSet all() {
        OrdinalSet a = OrdinalSet.range(0, tradeIds.length);
        return layer == null ? a : a.andNot(layer.cancelledOrdinals());
    }

    /**
     * The sum of the vectors of {@code set}, planned (VAR_GUIDE.md section 25): from the top of the primary hierarchy down, a node
     * the set covers whole is its aggregate; a node it covers but for a few trades is the aggregate minus those; a node it does not touch
     * is skipped; a book it covers in part sums the set's runs in it. Whatever the plan, the vector is the same (to the bit for whole
     * numbers, within rounding for others); the cost is the number of aggregates and uncovered rows, not the size of the nodes.
     */
    public double[] vector(OrdinalSet set, ParallelSums sums) {
        if (layer != null && layer.added() > 0 && set.intersects(layer.addedOrdinals())) {
            // the trades added during the day are summed on their own; the morning's ordinals go through the plan
            double[] acc = plannedVector(set.andNot(layer.addedOrdinals()), sums);
            set.and(layer.addedOrdinals()).forEach(o -> store.addInto(acc, o));
            return acc;
        }
        return plannedVector(set, sums);
    }

    private double[] plannedVector(OrdinalSet set, ParallelSums sums) {
        double[] acc = new double[store.width()];
        Node root = primaryRoot();
        if (root == null || set.isEmpty()) {
            return set.isEmpty() ? acc : sums.sum(store, set);
        }
        if (!anyWhole(set)) {                  // scattered leaves (a basket, a rule): no aggregate helps; one parallel pass over them
            return sums.sum(store, set);
        }
        Map<String, Integer> covered = new HashMap<>();
        for (Map.Entry<String, int[]> e : bookRange.entrySet()) {
            covered.put(e.getKey(), set.countIn(e.getValue()[0], e.getValue()[1]));
        }
        Deferred d = sharded() ? new Deferred() : null;
        plan(root, set, acc, covered, sums, d);
        // trades in no book of the hierarchy (none in a consistent batch) are summed as leaves
        OrdinalSet rest = set.andNot(root.members());
        if (d != null) {
            // a sharded date (DATA_ARCHITECTURE.md#13-var-sharding-how-it-is-built): the rows the plan adds and those it takes away, each set summed shard by shard by owners
            VarMath.addInto(acc, sums.sum(store, d.plus.build().or(rest)));
            OrdinalSet minus = d.minus.build();
            if (!minus.isEmpty()) {
                double[] m = sums.sum(store, minus);
                for (int j = 0; j < acc.length; j++) {
                    acc[j] -= m[j];
                }
            }
            return acc;
        }
        if (!rest.isEmpty()) {
            VarMath.addInto(acc, sums.sum(store, rest));
        }
        return acc;
    }

    private int count(Node n, Map<String, Integer> covered) {
        int c = 0;
        for (String b : n.books()) {
            c += covered.getOrDefault(b, 0);
        }
        return c;
    }

    private int size(Node n) {
        int s = 0;
        for (String b : n.books()) {
            int[] r = bookRange.get(b);
            s += r == null ? 0 : r[1] - r[0];
        }
        return s;
    }

    /** The rows a plan over a sharded date adds and takes away, gathered so each is one set asked of the owners (not run by run). */
    private static final class Deferred {
        final OrdinalSet.Builder plus = new OrdinalSet.Builder();
        final OrdinalSet.Builder minus = new OrdinalSet.Builder();
    }

    /**
     * The vectors of many sets, each the one {@link #vector} gives (to the bit): each set is summed as {@link #vector} sums it (in one
     * batch where that is cheaper).
     */
    public List<double[]> vectors(List<OrdinalSet> sets, ParallelSums sums) {
        return sets.size() < 2 || sharded() ? oneByOne(sets, sums) : batched(sets, sums);
    }

    private List<double[]> oneByOne(List<OrdinalSet> sets, ParallelSums sums) {
        return new ArrayList<>(sets.stream().map(s -> vector(s, sums)).toList());
    }

    /**
     * Many sets on a date held here (HIGH_PERFORMANCE_NATIVE.md section 6.1): the sets no aggregate helps (scattered cells of a cube, ad-hoc
     * trade sets: {@link #plannedVector} would sum them as they are) are summed together in one pass by {@link MultiSums} (on Java the
     * same bits as one at a time; on OpenBLAS within a relative 1e-12); the others take their plan as {@link #vector} does.
     */
    private List<double[]> batched(List<OrdinalSet> sets, ParallelSums sums) {
        double[][] out = new double[sets.size()][];
        List<OrdinalSet> direct = new ArrayList<>();
        List<Integer> at = new ArrayList<>();
        Node root = primaryRoot();
        for (int i = 0; i < sets.size(); i++) {
            OrdinalSet s = sets.get(i);
            boolean added = layer != null && layer.added() > 0 && s.intersects(layer.addedOrdinals());
            if (!added && !s.isEmpty() && (root == null || !anyWhole(s))) {
                direct.add(s);
                at.add(i);
            } else {
                out[i] = vector(s, sums);
            }
        }
        List<double[]> got = direct.isEmpty() ? List.of() : MultiSums.sums(store, direct, sums);
        for (int i = 0; i < got.size(); i++) {
            out[at.get(i)] = got.get(i);
        }
        return java.util.Arrays.asList(out);
    }

    /**
     * True when {@code set} holds some book of the hierarchy whole (then {@link #plannedVector} uses the aggregates). The books are
     * disjoint runs of ordinals: only the books the set's runs touch are looked at, each once, in ordinal order (the cost of a small set
     * is its runs, not the date's books); books that overlap (never built so) are each looked at, as before.
     */
    private boolean anyWhole(OrdinalSet set) {
        int[][] spans = bookSpans();
        if (spans == null) {
            return bookRange.values().stream().anyMatch(r -> r[1] > r[0] && set.countIn(r[0], r[1]) == r[1] - r[0]);
        }
        boolean[] found = {false};
        int[] next = {0};                                              // the first span not yet looked at (runs come in order)
        set.forEachRun((f, t) -> {
            if (found[0]) {
                return;
            }
            int lo = next[0];
            int hi = spans.length;
            while (lo < hi) {                                          // the first span at or after next[0] that ends after f
                int mid = (lo + hi) >>> 1;
                if (spans[mid][1] <= f) {
                    lo = mid + 1;
                } else {
                    hi = mid;
                }
            }
            int k = lo;
            for (; k < spans.length && spans[k][0] < t; k++) {
                if (set.countIn(spans[k][0], spans[k][1]) == spans[k][1] - spans[k][0]) {
                    found[0] = true;
                    return;
                }
            }
            next[0] = k;                       // a span looked at is counted over the whole set: never looked at again
        });
        return found[0];
    }

    /** The books' non-empty runs sorted by their start, once; null when two overlap. */
    private int[][] bookSpans() {
        int[][] s = bookSpans;
        if (s == null && !bookSpansOverlap) {
            s = bookRange.values().stream().filter(r -> r[1] > r[0]).map(r -> new int[] {r[0], r[1]})
                    .sorted(java.util.Comparator.comparingInt((int[] r) -> r[0])).toArray(int[][]::new);
            for (int i = 1; i < s.length; i++) {
                if (s[i][0] < s[i - 1][1]) {
                    bookSpansOverlap = true;
                    return null;
                }
            }
            bookSpans = s;
        }
        return s;
    }

    private volatile int[][] bookSpans;
    private volatile boolean bookSpansOverlap;

    /** True when this date's rows are sharded across Drishti*net members (DATA_ARCHITECTURE.md#13-var-sharding-how-it-is-built): a set is summed by the shards' owners. */
    public boolean sharded() {
        return store instanceof com.ash.drishtiplatform.risk.kernel.vector.SetSums s && s.sumsSets();
    }

    private void plan(Node n, OrdinalSet set, double[] acc, Map<String, Integer> covered, ParallelSums sums, Deferred d) {
        int c = count(n, covered);
        if (c == 0) {
            return;
        }
        int size = size(n);
        double[] agg = aggregates.get(n.id());
        if (c == size && agg != null) {
            VarMath.addInto(acc, agg);
            return;
        }
        int missing = size - c;
        if (agg != null && missing <= Math.max(16, c / 8)) {            // a node minus a few trades: its aggregate minus them
            VarMath.addInto(acc, agg);
            if (d != null) {
                for (String b : n.books()) {
                    int[] r = bookRange.get(b);
                    if (r != null && covered.getOrDefault(b, 0) < r[1] - r[0]) {
                        int[] at = {r[0]};
                        set.forEachRunIn(r[0], r[1], (f, t) -> {
                            d.minus.addRange(at[0], f);
                            at[0] = t;
                        });
                        d.minus.addRange(at[0], r[1]);
                    }
                }
                return;
            }
            double[] miss = new double[store.width()];
            for (String b : n.books()) {
                int[] r = bookRange.get(b);
                if (r != null && covered.getOrDefault(b, 0) < r[1] - r[0]) {
                    int[] at = {r[0]};                           // the gaps between the set's runs in the book
                    set.forEachRunIn(r[0], r[1], (f, t) -> {
                        store.addRangeInto(miss, at[0], f);
                        at[0] = t;
                    });
                    store.addRangeInto(miss, at[0], r[1]);
                }
            }
            for (int j = 0; j < acc.length; j++) {
                acc[j] -= miss[j];
            }
            return;
        }
        if (n.level().equals("book") || n.children().isEmpty()) {
            for (String b : n.books()) {
                int[] r = bookRange.get(b);
                if (r != null && d != null) {
                    set.forEachRunIn(r[0], r[1], (f, t) -> d.plus.addRange(f, t));
                } else if (r != null) {
                    set.forEachRunIn(r[0], r[1], (f, t) -> store.addRangeInto(acc, f, t));
                }
            }
            return;
        }
        for (String child : n.children()) {
            Node cn = nodes.get(child);
            if (cn != null) {
                plan(cn, set, acc, covered, sums, d);
            }
        }
    }

    /**
     * The nodes of the hierarchies from their rows ({@code id, hierarchy, level, name, parent}), books and limits: children from the
     * parents, each node's books those the date has trades in, its members the union of their runs.
     */
    static Map<String, Node> nodes(List<String[]> nodeRows, Map<String, List<String>> nodeBooks, Map<String, Double> nodeLimits,
            Map<String, int[]> books) {
        Map<String, List<String>> children = new HashMap<>();
        for (String[] r : nodeRows) {
            if (r[4] != null) {
                children.computeIfAbsent(r[4], k -> new ArrayList<>()).add(r[0]);
            }
        }
        Map<String, Node> out = new LinkedHashMap<>();
        for (String[] r : nodeRows) {
            List<String> bs = nodeBooks.getOrDefault(r[0], List.of()).stream().filter(books::containsKey).toList();
            int[] pairs = new int[2 * bs.size()];             // its books' runs, kept as runs (a few bytes, not a bitmap of the date)
            for (int i = 0; i < bs.size(); i++) {
                pairs[2 * i] = books.get(bs.get(i))[0];
                pairs[2 * i + 1] = books.get(bs.get(i))[1];
            }
            out.put(r[0], new Node(r[0], r[1], r[2], r[3], r[4], List.copyOf(children.getOrDefault(r[0], List.of())), bs,
                    nodeLimits.getOrDefault(r[0], Double.NaN), OrdinalSet.ofRuns(pairs)));
        }
        return out;
    }

    // ---------------------------------------------------------------------------------------------------------------------- building

    /**
     * Gathers one business date's rows in any order, then sorts them into hierarchy order and sums the aggregates, on the heap.
     */
    public static final class Builder {
        private final LocalDate businessDate;
        private final String scenarioSet;
        private final List<LocalDate> scenarioDates;
        private final RowStore vectors;
        private final java.util.concurrent.locks.ReentrantLock lock = new java.util.concurrent.locks.ReentrantLock();
        private final List<String> ids = new ArrayList<>();
        private Columns.Builder tradeCols = new Columns.Builder(TRADE_TEXTS, TRADE_NUMBERS);
        /** The trades' columns when they came whole ({@link #attributes}). */
        private Columns whole;
        private List<String> cellColumns = List.of();
        private List<HierarchySpec> columnSpecs = List.of();
        private Map<String, Double> columnLimits = Map.of();
        private Cells.Names columnNames = Cells.Names.NONE;
        private final java.util.Set<String> seen = new java.util.HashSet<>();
        private final List<String[]> nodeRows = new ArrayList<>();
        private final Map<String, List<String>> nodeBooks = new HashMap<>();
        private final Map<String, Double> nodeLimits = new HashMap<>();
        private int failed;
        private java.time.Clock clock;
        private java.util.function.Function<String, ScenarioFx.Rates> currencyRates;

        /** A date held on the heap, in float64 chunks of {@code rowsPerChunk} rows, within {@code budgetBytes} (8 bytes a value). */
        public Builder(LocalDate businessDate, String scenarioSet, List<LocalDate> scenarioDates, int rowsPerChunk, long budgetBytes) {
            this(businessDate, scenarioSet, scenarioDates, new VectorStore.Builder(scenarioDates.size(), rowsPerChunk, budgetBytes));
        }

        /**
         * A date whose rows gather in {@code rows} (the host's scratch rows, or a heap store): the book built from it is the same book,
         * bit for bit, as the heap one.
         */
        public Builder(LocalDate businessDate, String scenarioSet, List<LocalDate> scenarioDates, RowStore rows) {
            this.businessDate = businessDate;
            this.scenarioSet = scenarioSet;
            this.scenarioDates = scenarioDates;
            this.vectors = rows;
        }

        public int width() {
            return scenarioDates.size();
        }

        /**
         * The cell columns ({@link Cells}): the trades carry them as text columns after {@link #TRADE_TEXTS}, sort by them inside a book,
         * and are summed per cell. Set before the first row (a converted book takes its USD book's).
         */
        public Builder cells(List<String> columns) {
            if (!ids.isEmpty()) {
                throw new IllegalStateException("the cell columns are set before the first trade");
            }
            this.cellColumns = List.copyOf(columns);
            this.tradeCols = new Columns.Builder(Cells.textColumns(cellColumns), TRADE_NUMBERS);
            return this;
        }

        /** The hierarchies from the trades' promoted columns, nodes derived at build with {@code limits} (node id to USD); sets the cell columns. */
        public Builder columnHierarchies(List<HierarchySpec> specs, Map<String, Double> limits) {
            return columnHierarchies(specs, limits, Cells.Names.NONE);
        }

        /** The same, each node named from its reference entity ({@code names}; its own value when there is none). */
        public Builder columnHierarchies(List<HierarchySpec> specs, Map<String, Double> limits, Cells.Names names) {
            this.columnSpecs = List.copyOf(specs);
            this.columnLimits = limits == null ? Map.of() : Map.copyOf(limits);
            this.columnNames = names == null ? Cells.Names.NONE : names;
            return cells(Cells.columns(columnSpecs));
        }

        /** The trades' text columns, in the order {@link #trade} takes them: {@link #TRADE_TEXTS}, then the cell columns. */
        public List<String> textColumns() {
            return tradeCols.textColumns();
        }

        /**
         * The date's FX by currency (null: none), so the build also sums every node's PVs per trade currency ({@link CurrencyTotals});
         * a book built without has no totals.
         */
        public Builder currencyRates(java.util.function.Function<String, ScenarioFx.Rates> rates) {
            this.currencyRates = rates;
            return this;
        }

        /**
         * A trade's vector and attributes ({@link #TRADE_TEXTS}, {@link #TRADE_NUMBERS} order); a row with no vector is counted failed.
         * The same trade id twice is refused ({@link DuplicateTrade}): the date would count it twice in every node. Rows may arrive from
         * several reader threads.
         */
        public void trade(String id, double[] values, int length, String[] texts, double[] numbers) {
            lock.lock();
            try {
                if (!seen.add(id)) {
                    throw new DuplicateTrade(id);
                }
                if (length < 0) {
                    failed++;
                    return;
                }
                vectors.add(values, length);
                ids.add(id);
                tradeCols.add(texts, numbers);
            } finally {
                lock.unlock();
            }
        }

        private List<LeftOut> leftOut = List.of();

        /** The rows of the date the reader left out because they cannot be used. */
        public Builder leftOut(List<LeftOut> rows) {
            this.leftOut = rows;
            return this;
        }

        /**
         * A row's vector alone, in the order the rows will have in {@link #attributes}: a reader that knows every row's texts beforehand adds the
         * vectors as they come and the texts whole at the end. Not mixed with {@link #trade}.
         */
        public void vector(double[] values, int length) {
            vectors.add(values, length);
        }

        /**
         * The ids and attributes of the {@code n} rows added with {@link #vector}, a column at a time on {@code sums}' threads
         * ({@link #textColumns()}, {@link #TRADE_NUMBERS}). The ids are distinct: the caller has checked ({@link #trade} checks its own).
         */
        public void attributes(String[] rowIds, Columns.TextAt texts, Columns.NumberAt numbers, ParallelSums sums) {
            if (!ids.isEmpty() || rowIds.length != vectors.rows()) {
                throw new IllegalStateException("the attributes of " + rowIds.length + " rows for " + vectors.rows() + " vectors");
            }
            ids.addAll(java.util.Arrays.asList(rowIds));
            whole = Columns.of(rowIds.length, tradeCols.textColumns(), TRADE_NUMBERS, texts, numbers, sums);
        }

        /** Trades the batch had no vector for, counted as failed (a book built from another date's book carries its count over). */
        public Builder failedRows(int n) {
            lock.lock();
            try {
                failed += Math.max(0, n);
            } finally {
                lock.unlock();
            }
            return this;
        }

        /** A node of a hierarchy, with the books beneath it. */
        public void node(String id, String hierarchy, String level, String name, String parent, List<String> books, double limit) {
            nodeRows.add(new String[] {id, hierarchy, level, name, parent});
            nodeBooks.put(id, List.copyOf(books));
            nodeLimits.put(id, limit);
        }

        public int trades() {
            return ids.size();
        }

        /** The clock the load's duration is read from (the engine's context clock); without one the duration is 0. */
        public Builder clock(java.time.Clock c) {
            this.clock = c;
            return this;
        }

        /** Sorts, permutes, indexes and sums. */
        public VarBook build(ParallelSums sums) {
            long t0 = clock == null ? 0 : clock.millis();
            Columns cols = whole != null ? whole : tradeCols.build();
            int n = ids.size();
            int[] order = sortOrder(cols, n, sums);
            boolean sorted = true;
            for (int i = 0; i < n && sorted; i++) {
                sorted = order[i] == i;
            }
            Columns tcols = sorted ? cols : cols.permuted(order);
            String[] tids = new String[n];
            for (int i = 0; i < n; i++) {
                tids[i] = ids.get(order[i]);
            }
            // positions: runs of POSITION_ID in the sorted trades (a trade without one is a position of its own), never across a cell
            Cells.Layout lay = Cells.layout(tcols, tids, cellColumns);
            if (lay.renamed() != null) {
                tcols = tcols.withTexts("POSITION_ID", lay.renamed());
            }
            List<String> pids = lay.positionIds();
            List<int[]> runs = lay.runs();
            int[] posOf = lay.positionOf();
            Map<String, int[]> books = new LinkedHashMap<>(lay.books());
            books.putAll(lay.cells());                                   // a cell is summed as a book is (its own aggregate)
            int[] from = new int[pids.size()];
            int[] to = new int[pids.size()];
            for (int k = 0; k < pids.size(); k++) {
                from[k] = runs.get(k)[0];
                to[k] = runs.get(k)[1];
            }
            Columns pcols = positionColumns(tcols, from, to, sums);
            List<String[]> rows = new ArrayList<>(nodeRows);
            Map<String, List<String>> units = new HashMap<>(nodeBooks);
            Map<String, Double> limits = new HashMap<>(nodeLimits);
            List<java.util.concurrent.Callable<Cells.Derived>> hierarchies = new ArrayList<>();
            Columns sortedTrades = tcols;
            for (HierarchySpec s : columnSpecs) {
                hierarchies.add(() -> Cells.derive(s, sortedTrades, cellColumns.isEmpty() ? lay.books() : lay.cells(), lay.books(), columnLimits, columnNames));
            }
            for (Cells.Derived d : sums.all(hierarchies)) {            // each on its own, put together in the configured order
                rows.addAll(d.rows());
                units.putAll(d.units());
                limits.putAll(d.limits());
            }
            Map<String, Node> nodes = nodes(rows, units, limits, books);
            String[] positionIds = pids.toArray(new String[0]);
            Vectors store = vectors.ordered(order, sorted);
            Map<String, double[]> agg = aggregates(store, books, nodes, sums);
            CurrencyTotals ct = currencyRates == null ? null : CurrencyTotals.build(store, tcols, books, nodes, currencyRates, sums);
            long ms = clock == null ? 0 : clock.millis() - t0;
            return new VarBook(businessDate, scenarioSet, scenarioDates, store, tids, tcols, posOf, positionIds, from, to, pcols, nodes, books,
                    agg, failed, ms, ct, cellColumns, lay.split()).leaving(leftOut);
        }

        /** Every book's vector (one pass per book run, on the pool), then every node's bottom-up from the roots; all in float64. */
        private static Map<String, double[]> aggregates(Vectors store, Map<String, int[]> books, Map<String, Node> nodes, ParallelSums sums) {
            Map<String, double[]> agg = new ConcurrentHashMap<>();
            List<String> bookNames = new ArrayList<>(books.keySet());
            List<OrdinalSet> bookSets = bookNames.stream().map(b -> OrdinalSet.range(books.get(b)[0], books.get(b)[1])).toList();
            double[][] bookVecs = sums.sums(store, bookSets);
            for (int i = 0; i < bookNames.size(); i++) {
                agg.put(bookNames.get(i), bookVecs[i]);
            }
            for (Node node : nodes.values()) {
                if (node.parent() == null) {
                    sumUp(node, nodes, agg, store.width());
                }
            }
            return agg;
        }

        /**
         * A position's columns from its run of trades (VAR_GUIDE.md section 15.6: Drishti derives positions; nothing upstream sends them): the
         * first trade's instrument, hierarchy, product and rule; the direction of the net quantity; the counterparty when every trade
         * has the same one (else empty); the tags of every trade; the signed and gross quantities, the market value (the trades' PV)
         * and the counts. Every position is worked out on its own, many at once.
         */
        static Columns positionColumns(Columns t, int[] from, int[] to, ParallelSums sums) {
            int p = from.length;
            String[][] texts = new String[p][];
            double[][] numbers = new double[p][];
            sums.ranges(p, 1_024, (a, b) -> {
                for (int k = a; k < b; k++) {
                    int[] m = new int[to[k] - from[k]];
                    for (int i = 0; i < m.length; i++) {
                        m[i] = from[k] + i;
                    }
                    Object[] row = positionRow(t, m);
                    texts[k] = (String[]) row[0];
                    numbers[k] = (double[]) row[1];
                }
            });
            return Columns.of(p, POSITION_TEXTS, POSITION_NUMBERS, (c, r) -> texts[r][c], (c, r) -> numbers[r][c], sums);
        }

        /** A position's texts and numbers ({@link #POSITION_TEXTS}, {@link #POSITION_NUMBERS}) from its member trades (in order). */
        static Object[] positionRow(Columns t, int[] members) {
            int from = members.length == 0 ? 0 : members[0];
            String[] texts = new String[POSITION_TEXTS.size()];
            for (int c = 0; c < texts.length; c++) {
                String col = POSITION_TEXTS.get(c);
                texts[c] = t.has(col) ? t.text(col, from) : null;
            }
            double q = 0;
            double mv = 0;
            double gross = 0;
            int longs = 0;
            int shorts = 0;
            boolean anyPv = false;
            String cpty = t.text("COUNTERPARTY", from);
            java.util.TreeSet<String> tags = new java.util.TreeSet<>();
            for (int o : members) {
                double tq = t.number("QUANTITY", o);
                if (!Double.isNaN(tq)) {
                    q += tq;
                    gross += Math.abs(tq);
                    longs += tq > 0 ? 1 : 0;
                    shorts += tq < 0 ? 1 : 0;
                }
                double pv = t.number("PV", o);
                if (!Double.isNaN(pv)) {
                    mv += pv;
                    anyPv = true;
                }
                if (cpty != null && !cpty.equals(t.text("COUNTERPARTY", o))) {
                    cpty = "";
                }
                String tg = t.text("TAGS", o);
                if (tg != null && !tg.isEmpty()) {
                    tags.addAll(List.of(tg.split("\\|")));
                }
            }
            if (texts[POSITION_TEXTS.indexOf("INSTRUMENT_ID")] == null) {
                texts[POSITION_TEXTS.indexOf("INSTRUMENT_ID")] = t.text("POSITION_ID", from);
            }
            texts[POSITION_TEXTS.indexOf("DIRECTION")] = q > 0 ? "LONG" : q < 0 ? "SHORT" : "FLAT";
            texts[POSITION_TEXTS.indexOf("COUNTERPARTY")] = cpty;
            texts[POSITION_TEXTS.indexOf("TAGS")] = String.join("|", tags);
            texts[POSITION_TEXTS.indexOf("STATUS")] = q == 0 ? "flat" : "open";
            texts[POSITION_TEXTS.indexOf("POSITION_TYPE")] = members.length > 1 ? "fungible" : "single-trade";
            return new Object[] {texts, new double[] {q, anyPv ? mv : Double.NaN, gross, members.length, longs, shorts}};
        }

        static double[] sumUp(Node n, Map<String, Node> nodes, Map<String, double[]> agg, int width) {
            double[] acc = new double[width];
            if (n.children().isEmpty()) {
                for (String b : n.books()) {
                    double[] v = agg.get(b);
                    if (v != null) {
                        VarMath.addInto(acc, v);
                    }
                }
            } else {
                for (String c : n.children()) {
                    Node cn = nodes.get(c);
                    if (cn != null) {
                        VarMath.addInto(acc, sumUp(cn, nodes, agg, width));
                    }
                }
            }
            agg.put(n.id(), acc);
            return acc;
        }

        /**
         * Rows ordered by legal entity, desk, book, the cell columns, position and trade id (a missing text sorts as an empty one). The columns
         * before the position have few values: their rows are put into groups by the values' ranks, in order; then each group is sorted by
         * position and id, several groups at once. The order is total (no trade id comes twice), so it depends on neither.
         */
        private int[] sortOrder(Columns c, int n, ParallelSums sums) {
            List<String> sortKeys = new ArrayList<>(Cells.SORTED);
            sortKeys.addAll(Cells.sortExtras(cellColumns));
            int[] group = new int[n];
            int groups = 1;
            for (String k : sortKeys) {
                groups = refine(group, groups, c.codeColumn(k), c.dictionary(k));
            }
            int[] start = new int[groups + 1];
            for (int g : group) {
                start[g + 1]++;
            }
            for (int g = 0; g < groups; g++) {
                start[g + 1] += start[g];
            }
            int[] idx = new int[n];
            int[] next = java.util.Arrays.copyOf(start, groups);
            for (int i = 0; i < n; i++) {
                idx[next[group[i]]++] = i;
            }
            int[] position = c.codeColumn("POSITION_ID");
            String[] names = c.dictionary("POSITION_ID");
            java.util.Comparator<Integer> byIds = (a, b) -> {
                int pa = position == null ? -1 : position[a];
                int pb = position == null ? -1 : position[b];
                int r = pa == pb ? 0 : (pa < 0 ? "" : names[pa]).compareTo(pb < 0 ? "" : names[pb]);
                return r != 0 ? r : ids.get(a).compareTo(ids.get(b));
            };
            sums.ranges(groups, 1, (g0, g1) -> {
                for (int g = g0; g < g1; g++) {
                    int size = start[g + 1] - start[g];
                    if (size > 1) {
                        Integer[] rows = new Integer[size];
                        for (int i = 0; i < size; i++) {
                            rows[i] = idx[start[g] + i];
                        }
                        java.util.Arrays.sort(rows, byIds);
                        for (int i = 0; i < size; i++) {
                            idx[start[g] + i] = rows[i];
                        }
                    }
                }
            });
            return idx;
        }

        /** Splits the rows' groups (numbered in order) by one more column's values, in the values' order; the number of groups then. */
        private static int refine(int[] group, int groups, int[] codes, String[] dictionary) {
            if (codes == null) {
                return groups;
            }
            java.util.TreeMap<String, Integer> sorted = new java.util.TreeMap<>();
            sorted.put("", 0);
            for (String v : dictionary) {
                sorted.put(v, 0);
            }
            int at = 0;
            for (Map.Entry<String, Integer> e : sorted.entrySet()) {
                e.setValue(at++);
            }
            int[] rank = new int[dictionary.length];
            for (int i = 0; i < rank.length; i++) {
                rank[i] = sorted.get(dictionary[i]);
            }
            int values = sorted.size();
            // the pairs (group, value) that occur, numbered in order
            long[] pair = new long[group.length];
            for (int i = 0; i < pair.length; i++) {
                pair[i] = (long) group[i] * values + (codes[i] < 0 ? 0 : rank[codes[i]]);    // a missing text ranks as "", the least
            }
            java.util.Map<Long, Integer> number = new HashMap<>();
            long last = -1;
            for (long x : pair) {
                if (x != last) {
                    number.put(x, 0);
                    last = x;
                }
            }
            long[] all = number.keySet().stream().mapToLong(Long::longValue).sorted().toArray();
            for (int i = 0; i < all.length; i++) {
                number.put(all[i], i);
            }
            last = -1;
            int now = 0;
            for (int i = 0; i < pair.length; i++) {
                if (pair[i] != last) {
                    last = pair[i];
                    now = number.get(last);
                }
                group[i] = now;
            }
            return Math.max(1, all.length);
        }
    }
}
