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

import com.ash.drishtiplatform.risk.kernel.vector.GroupedVectors;
import com.ash.drishtiplatform.risk.kernel.vector.MappedMatrix;
import com.ash.drishtiplatform.risk.kernel.vector.Vectors;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * The hot file of one business date (VAR_GUIDE.md section 26, format 2: 2.8.0's format 1 with the optional {@code CTOT} section, 2.9.4): a local, write-once, little-endian file under the
 * data folder that holds everything the engine needs to answer a date without the lake: the trades' and positions' columns and ids, the
 * positions' runs, the books and nodes, the node aggregates in float64, and the vectors as a <b>float32</b> matrix of <b>positions</b> in
 * hierarchy order (plus the trades of positions of more than one trade). It is memory-mapped: the heap keeps the aggregates, columns and
 * links; the vectors stay in the file's pages, resident only while used. A history date is opened by mapping its file, without reading
 * the lake again.
 *
 * <pre>
 * offset  bytes  field
 * 0       8      magic "DRSHVAR1"
 * 8       4      format version (1)
 * 12      4      flags: bit 0 float32 matrices (0: float64, a kept image only), bit 1 trade matrix present
 * 16      4      business date as yyyymmdd
 * 20      4      N, the vector width
 * 24      4      P, positions (rows of PMAT)
 * 28      4      T, trades
 * 32      4      M, aggregates (books and nodes)
 * 36      4      S, sections
 * 40      32     SCENARIO_SET_ID (UTF-8, zero padded)
 * 72      64     inputs digest: SHA-256 (hex) of the inputs the date was built from
 * 136     32     BATCH_ID (UTF-8, zero padded)
 * 168     8      written at (epoch milliseconds)
 * 176     8      failed rows (no vector)
 * 184     4      Q, rows of TMAT
 * 188     68     reserved (zero)
 * 256     S x 32 section table: {id int32 (four ASCII letters), reserved int32, offset int64, length int64, crc32c int32, pad int32}
 * </pre>
 *
 * Sections: {@code META} (the server's JSON: intake, versions, rules), {@code SCEN} (scenario days), {@code TIDS}, {@code TCOL},
 * {@code PIDS}, {@code PRUN}, {@code PCOL}, {@code BOOK}, {@code NODE}, {@code AKEY}, {@code AGGS} (float64 M x N), {@code TMAP} (trade to
 * TMAT row), {@code CTOT} (a USD book's per-trade-currency totals of every node, float64, {@link CurrencyTotals}; optional), {@code CELL} (format 3:
 * the split positions' count and the cell columns, {@link Cells}), {@code LEFT} (the rows left out because they cannot be used, optional),
 * {@code PMAT} (float32 P x N, 64-byte aligned), {@code TMAT} (float32 Q x N, 64-byte aligned). Every section carries a CRC32C; the
 * small ones are checked on open, the matrices by {@link #verify}.
 *
 * <p>A kept image may hold its {@code PMAT} and {@code TMAT} rows as float64 instead ({@link #write}): the reference the float32 rows are
 * measured against. The header says which form it is and {@link #open} reads that form only.
 */
public final class VarHotFile {

    public static final int VERSION = 2;
    /**
     * The format of a date with cells (2.9.5, {@link Cells}): format 2 with the {@code CELL} section (the cell columns and the positions
     * split at a cell's edge); its {@code BOOK} section holds the cells' runs beside the books'. A date without cells is still written as 2.
     */
    public static final int VERSION_CELLS = 3;
    private static byte[] magic() {
        return "DRSHVAR1".getBytes(StandardCharsets.US_ASCII);
    }
    static final int HEADER = 256;
    /** Header flag: the position and trade rows are float32; without it they are float64. */
    public static final int FLOAT32 = 1;
    /** Header flag: the file holds one shard's rows of a sharded date (its {@code RANG} section says which, DATA_ARCHITECTURE.md#13-var-sharding-how-it-is-built). */
    public static final int RANGE = 4;
    /** Header flag: a shard's skeleton, without its matrices (sent to the members that do not own the shard). */
    public static final int SKELETON = 8;

    /** What the header says, read without opening the date (to check a file is the one for the inputs now). */
    public record Header(int version, LocalDate businessDate, int width, int positions, int trades, int aggregates, int tradeRows,
            String scenarioSet, String digest, String batchId, long writtenAt, long failed, MappedMatrix.Type rows) {}

    /** The date's content for {@link #write}: everything the book holds, in hierarchy order. */
    record Content(LocalDate businessDate, String scenarioSet, List<LocalDate> scenarioDates, String[] tradeIds, Columns trades,
            String[] positionIds, int[] posFrom, int[] posTo, Columns positions, Map<String, int[]> bookRange, Map<String, VarBook.Node> nodes,
            Map<String, double[]> aggregates, int failed, String batchId, String digest, String meta, CurrencyTotals totals,
            List<String> cellColumns, int splitPositions, String range) {}

    private VarHotFile() {}

    private static ByteBuffer header(Content c, MappedMatrix.Type rows, int n, int p, int t, int m, int q, int sections, long writtenAt) {
        ByteBuffer h = ByteBuffer.allocate(HEADER).order(ByteOrder.LITTLE_ENDIAN);
        h.put(magic()).putInt(c.cellColumns().isEmpty() ? VERSION : VERSION_CELLS).putInt((rows == MappedMatrix.Type.FLOAT32 ? FLOAT32 : 0) | (q > 0 ? 2 : 0) | (c.range() != null ? RANGE : 0));
        LocalDate d = c.businessDate();
        h.putInt(d.getYear() * 10_000 + d.getMonthValue() * 100 + d.getDayOfMonth());
        h.putInt(n).putInt(p).putInt(t).putInt(m).putInt(sections);
        fixed(h, c.scenarioSet(), 32);
        fixed(h, c.digest(), 64);
        fixed(h, c.batchId(), 32);
        h.putLong(writtenAt).putLong(c.failed()).putInt(q);
        h.position(HEADER);
        h.flip();
        return h;
    }

    private static void fixed(ByteBuffer h, String s, int width) {
        byte[] b = (s == null ? "" : s).getBytes(StandardCharsets.UTF_8);
        int len = Math.min(width, b.length);
        h.put(b, 0, len);
        for (int i = len; i < width; i++) {
            h.put((byte) 0);
        }
    }

    // ------------------------------------------------------------------------------------------------- the same layout, elsewhere

    /** Where a book's hot layout is written part by part (a host's kept image: ENGINE_SPEC 18 rule 8): sections, then matrices by row. */
    public interface Sink {

        /** A small section, whole. */
        void section(String name, byte[] bytes) throws IOException;

        /** A matrix of {@code rows} rows of {@code width} values stored as {@code type}; {@code source} fills row {@code i} in float64. */
        void matrix(String name, int rows, int width, MappedMatrix.Type type, RowSource source) throws IOException;
    }

    /** Fills one row of a matrix (float64; a float32 matrix narrows each value once). */
    @FunctionalInterface
    public interface RowSource {
        void row(int i, double[] into);
    }

    /** Where a hot layout is read from: a section's bytes (null when absent), a matrix's rows read in place. */
    public interface Parts {

        ByteBuffer section(String name) throws IOException;

        Vectors matrix(String name, int rows, int width, MappedMatrix.Type type) throws IOException;
    }

    /**
     * A built book (on the heap, in hierarchy order) written in the hot layout to {@code sink}: the small sections ({@code HEAD} the header
     * as the file's first 256 bytes), then {@code PMAT} (each position the float64 sum of its trades' rows in ordinal order, narrowed once
     * when {@code rows} is float32), {@code TMAT} (the trades of positions of several trades, the same type) and {@code AGGS} (float64). The
     * float32 rows a book opened from them ({@link #open(Parts, long)}) reads are those {@link VarBook#withFloat32Rows()} builds: the same bits.
     */
    public static void write(Sink sink, VarBook b, MappedMatrix.Type rows, String meta, java.time.Clock clock) throws IOException {
        Content c = new Content(b.businessDate(), b.scenarioSet(), b.scenarioDates(), b.tradeIdsArray(), b.trades(), b.positionIdsArray(),
                b.posFromArray(), b.posToArray(), b.positions(), b.bookRanges(), b.nodes(), b.morningAggregates(), b.failed(), null, "", meta,
                b.currencyTotals(), b.cellColumns(), b.splitPositions(), null);
        Vectors store = b.store();
        int n = store.width();
        int p = c.positionIds().length;
        int t = c.tradeIds().length;
        int[] memberRow = new int[t];
        int q = 0;
        for (int k = 0; k < p; k++) {
            boolean several = c.posTo()[k] - c.posFrom()[k] > 1;
            for (int o = c.posFrom()[k]; o < c.posTo()[k]; o++) {
                memberRow[o] = several ? q++ : -1;
            }
        }
        int[] tradeOfRow = new int[q];
        for (int o = 0; o < t; o++) {
            if (memberRow[o] >= 0) {
                tradeOfRow[memberRow[o]] = o;
            }
        }
        List<String> keys = new ArrayList<>(c.aggregates().keySet());
        ByteBuffer head = header(c, rows, n, p, t, keys.size(), q, 0, clock.millis());
        byte[] hb = new byte[head.remaining()];
        head.get(hb);
        sink.section("HEAD", hb);
        sink.section("META", c.meta() == null ? new byte[0] : c.meta().getBytes(StandardCharsets.UTF_8));
        sink.section("SCEN", scen(c.scenarioDates()));
        sink.section("TIDS", strings(c.tradeIds()));
        sink.section("TCOL", columns(c.trades()));
        sink.section("PIDS", strings(c.positionIds()));
        sink.section("PRUN", runs(c.posFrom(), c.posTo()));
        sink.section("PCOL", columns(c.positions()));
        sink.section("BOOK", books(c.bookRange()));
        sink.section("NODE", nodes(c.nodes()));
        sink.section("AKEY", strings(keys.toArray(new String[0])));
        sink.section("TMAP", ints(memberRow));
        if (c.totals() != null) {
            sink.section("CTOT", c.totals().write());
        }
        if (!c.cellColumns().isEmpty()) {
            Out cell = new Out();
            cell.putInt(c.splitPositions()).putInt(c.cellColumns().size());
            c.cellColumns().forEach(cell::putString);
            sink.section("CELL", cell.bytes());
        }
        if (!b.leftOut().isEmpty()) {
            Out left = new Out();
            left.putInt(b.leftOut().size());
            b.leftOut().forEach(r -> left.putString(r.input()).putString(r.row()).putString(r.trade()).putString(r.why()));
            sink.section("LEFT", left.bytes());
        }
        int[] from = c.posFrom();
        int[] to = c.posTo();
        sink.matrix("PMAT", p, n, rows, (k, into) -> {
            java.util.Arrays.fill(into, 0.0);
            store.addRangeInto(into, from[k], to[k]);
        });
        if (q > 0) {
            sink.matrix("TMAT", q, n, rows, (r, into) -> store.copy(tradeOfRow[r], into));
        }
        Map<String, double[]> agg = c.aggregates();
        sink.matrix("AGGS", keys.size(), n, MappedMatrix.Type.FLOAT64, (r, into) -> System.arraycopy(agg.get(keys.get(r)), 0, into, 0, n));
    }

    /**
     * A book read from a hot layout's {@code parts} ({@link #write(Sink, VarBook, String, java.time.Clock)}): the small sections onto the heap (the book's
     * skeleton), the matrices read in place where the host keeps them (its rows and aggregates never on the heap).
     */
    public static VarBook open(Parts parts, long loadMillis) throws IOException {
        Header h = header(need(parts, "HEAD"));
        String meta = new String(new In(need(parts, "META")).bytes(), StandardCharsets.UTF_8);
        List<LocalDate> scen = new ArrayList<>();
        In s = new In(need(parts, "SCEN"));
        for (int i = s.getInt(); i > 0; i--) {
            scen.add(LocalDate.ofEpochDay(s.getInt()));
        }
        String[] tids = new In(need(parts, "TIDS")).strings();
        Columns tcols = new In(need(parts, "TCOL")).columns();
        String[] pids = new In(need(parts, "PIDS")).strings();
        In r = new In(need(parts, "PRUN"));
        int p = r.getInt();
        int[] from = new int[p];
        int[] to = new int[p];
        for (int i = 0; i < p; i++) {
            from[i] = r.getInt();
            to[i] = r.getInt();
        }
        Columns pcols = new In(need(parts, "PCOL")).columns();
        Map<String, int[]> bookRange = new LinkedHashMap<>();
        In b = new In(need(parts, "BOOK"));
        for (int i = b.getInt(); i > 0; i--) {
            bookRange.put(b.getString(), new int[] {b.getInt(), b.getInt()});
        }
        Map<String, VarBook.Node> nodes = readNodes(new In(need(parts, "NODE")), bookRange);
        String[] aggKeys = new In(need(parts, "AKEY")).strings();
        In tm = new In(need(parts, "TMAP"));
        int[] memberRow = tm.ints(tm.getInt());
        ByteBuffer ct = parts.section("CTOT");
        CurrencyTotals totals = ct == null ? null : CurrencyTotals.read(new In(ct), h.width());
        List<String> cellColumns = new ArrayList<>();
        int split = 0;
        ByteBuffer cb = parts.section("CELL");
        if (cb != null) {
            In cs = new In(cb);
            split = cs.getInt();
            for (int i = cs.getInt(); i > 0; i--) {
                cellColumns.add(cs.getString());
            }
        }
        List<VarBook.LeftOut> left = new ArrayList<>();
        ByteBuffer lb = parts.section("LEFT");
        if (lb != null) {
            In ls = new In(lb);
            for (int i = ls.getInt(); i > 0; i--) {
                left.add(new VarBook.LeftOut(ls.getString(), ls.getString(), ls.getString(), ls.getString()));
            }
        }
        int[] posOf = new int[tids.length];
        for (int k = 0; k < pids.length; k++) {
            java.util.Arrays.fill(posOf, from[k], to[k], k);
        }
        Vectors positions = parts.matrix("PMAT", h.positions(), h.width(), h.rows());
        Vectors trades = h.tradeRows() > 0 ? parts.matrix("TMAT", h.tradeRows(), h.width(), h.rows()) : null;
        Map<String, double[]> agg = new MappedAggregates(parts.matrix("AGGS", aggKeys.length, h.width(), MappedMatrix.Type.FLOAT64),
                java.util.Arrays.asList(aggKeys));
        Vectors store = new GroupedVectors(positions, trades, posOf, from, to, memberRow);
        return new VarBook(h.businessDate(), h.scenarioSet(), scen, store, tids, tcols, posOf, pids, from, to, pcols, nodes, bookRange, agg,
                (int) h.failed(), loadMillis, totals, cellColumns, split).leaving(left);
    }

    private static ByteBuffer need(Parts parts, String name) throws IOException {
        ByteBuffer b = parts.section(name);
        if (b == null) {
            throw new IOException("the hot layout has no " + name + " section");
        }
        return b.duplicate().order(ByteOrder.LITTLE_ENDIAN);
    }

    private static byte[] scen(List<LocalDate> dates) {
        Out o = new Out();
        o.putInt(dates.size());
        dates.forEach(d -> o.putInt((int) d.toEpochDay()));
        return o.bytes();
    }

    private static byte[] strings(String[] values) {
        Out o = new Out();
        o.putInt(values.length);
        for (String v : values) {
            o.putString(v);
        }
        return o.bytes();
    }

    private static byte[] ints(int[] values) {
        Out o = new Out();
        o.putInt(values.length).putInts(values);
        return o.bytes();
    }

    private static byte[] runs(int[] from, int[] to) {
        Out o = new Out();
        o.putInt(from.length);
        for (int i = 0; i < from.length; i++) {
            o.putInt(from[i]).putInt(to[i]);
        }
        return o.bytes();
    }

    private static byte[] columns(Columns c) {
        Out o = new Out();
        o.putInt(c.rows());
        List<String> texts = c.textColumns();
        o.putInt(texts.size());
        for (String col : texts) {
            o.putString(col);
            String[] dict = c.dictionary(col);
            o.putInt(dict.length);
            for (String v : dict) {
                o.putString(v);
            }
            o.putInts(c.codeColumn(col));
        }
        List<String> nums = c.numberColumns();
        o.putInt(nums.size());
        for (String col : nums) {
            o.putString(col);
            o.putDoubles(c.numberColumn(col));
        }
        return o.bytes();
    }

    private static byte[] books(Map<String, int[]> bookRange) {
        Out o = new Out();
        o.putInt(bookRange.size());
        bookRange.forEach((b, r) -> o.putString(b).putInt(r[0]).putInt(r[1]));
        return o.bytes();
    }

    private static byte[] nodes(Map<String, VarBook.Node> nodes) {
        Out o = new Out();
        o.putInt(nodes.size());
        for (VarBook.Node n : nodes.values()) {
            o.putString(n.id()).putString(n.hierarchy()).putString(n.level()).putString(n.name()).putString(n.parent()).putDouble(n.limit());
            o.putInt(n.books().size());
            n.books().forEach(o::putString);
        }
        return o.bytes();
    }

    // ------------------------------------------------------------------------------------------------------------------- reading

    static Header header(ByteBuffer h) {
        byte[] magic = new byte[8];
        h.get(magic);
        if (!java.util.Arrays.equals(magic, magic())) {
            throw new IllegalArgumentException("not a VaR hot file");
        }
        int version = h.getInt();
        if (version != VERSION && version != VERSION_CELLS) {
            throw new IllegalArgumentException("hot file format " + version + ", this server reads " + VERSION + " and " + VERSION_CELLS);
        }
        MappedMatrix.Type rows = (h.getInt() & FLOAT32) != 0 ? MappedMatrix.Type.FLOAT32 : MappedMatrix.Type.FLOAT64;
        int ymd = h.getInt();
        int n = h.getInt();
        int p = h.getInt();
        int t = h.getInt();
        int m = h.getInt();
        h.getInt();
        String set = text(h, 32);
        String digest = text(h, 64);
        String batch = text(h, 32);
        long written = h.getLong();
        long failed = h.getLong();
        int q = h.getInt();
        return new Header(version, LocalDate.of(ymd / 10_000, ymd / 100 % 100, ymd % 100), n, p, t, m, q, set, digest, batch, written, failed, rows);
    }

    private static String text(ByteBuffer h, int width) {
        byte[] b = new byte[width];
        h.get(b);
        int len = 0;
        while (len < width && b[len] != 0) {
            len++;
        }
        return new String(b, 0, len, StandardCharsets.UTF_8);
    }

    private static Map<String, VarBook.Node> readNodes(In in, Map<String, int[]> bookRange) {
        List<String[]> rows = new ArrayList<>();
        Map<String, List<String>> books = new LinkedHashMap<>();
        Map<String, Double> limits = new LinkedHashMap<>();
        for (int i = in.getInt(); i > 0; i--) {
            String[] r = {in.getString(), in.getString(), in.getString(), in.getString(), in.getString()};
            limits.put(r[0], in.getDouble());
            List<String> bs = new ArrayList<>();
            for (int k = in.getInt(); k > 0; k--) {
                bs.add(in.getString());
            }
            rows.add(r);
            books.put(r[0], bs);
        }
        return VarBook.nodes(rows, books, limits, bookRange);
    }

    // ------------------------------------------------------------------------------------------------------- little-endian buffers

    /** A growing little-endian buffer for the small sections. */
    static final class Out {
        private ByteBuffer b = ByteBuffer.allocate(1 << 12).order(ByteOrder.LITTLE_ENDIAN);

        private void room(int n) {
            if (b.remaining() < n) {
                long want = Math.max((long) b.capacity() * 2, (long) b.position() + n);
                if (want > Integer.MAX_VALUE - 8) {
                    throw new IllegalStateException("a hot file section larger than 2 GB");
                }
                ByteBuffer g = ByteBuffer.allocate((int) want).order(ByteOrder.LITTLE_ENDIAN);
                b.flip();
                g.put(b);
                b = g;
            }
        }

        Out putInt(int v) {
            room(4);
            b.putInt(v);
            return this;
        }

        Out putDouble(double v) {
            room(8);
            b.putDouble(v);
            return this;
        }

        Out putInts(int[] v) {
            room(Math.multiplyExact(4, v.length));
            b.asIntBuffer().put(v);
            b.position(b.position() + 4 * v.length);
            return this;
        }

        Out putDoubles(double[] v) {
            room(Math.multiplyExact(8, v.length));
            b.asDoubleBuffer().put(v);
            b.position(b.position() + 8 * v.length);
            return this;
        }

        /** A text as its UTF-8 length and bytes; null as length -1. */
        Out putString(String s) {
            if (s == null) {
                return putInt(-1);
            }
            byte[] u = s.getBytes(StandardCharsets.UTF_8);
            putInt(u.length);
            room(u.length);
            b.put(u);
            return this;
        }

        byte[] bytes() {
            return java.util.Arrays.copyOf(b.array(), b.position());
        }
    }

    /** Reads what {@link Out} wrote. */
    static final class In {
        private final ByteBuffer b;

        In(ByteBuffer b) {
            this.b = b;
        }

        int getInt() {
            return b.getInt();
        }

        double getDouble() {
            return b.getDouble();
        }

        int[] ints(int n) {
            int[] v = new int[n];
            b.asIntBuffer().get(v);
            b.position(b.position() + 4 * n);
            return v;
        }

        double[] doubles(int n) {
            double[] v = new double[n];
            b.asDoubleBuffer().get(v);
            b.position(b.position() + 8 * n);
            return v;
        }

        String getString() {
            int len = b.getInt();
            if (len < 0) {
                return null;
            }
            byte[] u = new byte[len];
            b.get(u);
            return new String(u, StandardCharsets.UTF_8);
        }

        byte[] bytes() {
            byte[] u = new byte[b.remaining()];
            b.get(u);
            return u;
        }

        String[] strings() {
            String[] out = new String[getInt()];
            for (int i = 0; i < out.length; i++) {
                out[i] = getString();
            }
            return out;
        }

        Columns columns() {
            int rows = getInt();
            Map<String, String[]> dicts = new LinkedHashMap<>();
            Map<String, int[]> codes = new LinkedHashMap<>();
            for (int c = getInt(); c > 0; c--) {
                String col = getString();
                String[] dict = new String[getInt()];
                for (int i = 0; i < dict.length; i++) {
                    dict[i] = getString();
                }
                int[] code = ints(rows);
                dicts.put(col, dict);
                codes.put(col, code);
            }
            Map<String, double[]> numbers = new LinkedHashMap<>();
            for (int c = getInt(); c > 0; c--) {
                String col = getString();
                double[] v = doubles(rows);
                numbers.put(col, v);
            }
            return Columns.of(rows, dicts, codes, numbers);
        }
    }
}
