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

import com.ash.drishtiplatform.api.engine.EngineException;
import com.ash.drishtiplatform.api.engine.FloatVectors;
import com.ash.drishtiplatform.api.engine.Image;
import com.ash.drishtiplatform.api.engine.ImageWriter;
import com.ash.drishtiplatform.quant.exposure.CsaTerms;
import com.ash.drishtiplatform.risk.ccr.calc.ExposureBook;
import com.ash.drishtiplatform.quant.exposure.ExposureGrid;
import com.ash.drishtiplatform.quant.exposure.ExposureMath;
import com.ash.drishtiplatform.risk.kernel.vector.Vectors;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.FloatBuffer;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * An exposure book in the host's kept image (ENGINE_SPEC 18 rule 8), as Drishti's mapped exposure tier keeps a date in its hot file
 * ({@code ExposureHotFile}: the skeleton, then every netting set's value, exposure and negative exposure rows in float32): the parts
 * {@code skeleton} (the run, the sets with their CSA terms and flags, the trades), {@code v}, {@code e} and {@code n} (float32 rows, P wide).
 * Written once through the host's {@link ImageWriter} from the heap book of float32 rows, then read in place: a session that finds the image
 * (a restart, a second session of the same inputs) reads no path row to answer a scope. The grid is the run's (read from the run row).
 * The rows are read as the heap book's float32 rows are read (each value widened, a row copied as zero plus the row, sums in row order),
 * so the image and the heap give the same bits.
 */
final class CcrImage {

    static final String SKELETON = "skeleton";
    static final String V = "v";
    static final String E = "e";
    static final String N = "n";
    private static final int FORMAT = 2;

    private CcrImage() {
    }

    /** Writes the book's skeleton and its three matrices (float32). */
    static void write(ImageWriter w, ExposureBook b) throws EngineException {
        w.bytes(SKELETON, ByteBuffer.wrap(skeleton(b)));
        floats(w, V, b.valueRows());
        floats(w, E, b.exposureRows());
        floats(w, N, b.negativeRows());
    }

    private static void floats(ImageWriter w, String part, Vectors m) throws EngineException {
        int width = m.width();
        double[] row = new double[width];
        w.floats(part, m.rows(), width, (i, into) -> {
            m.read(i, row);                                             // the float32 rows as kept (widened): narrowed back exactly
            for (int j = 0; j < width; j++) {
                into[j] = (float) row[j];
            }
        });
    }

    /** The book read from the image: the skeleton from its part, the matrices in place. */
    static ExposureBook read(Image image, ExposureGrid grid) throws EngineException {
        Skeleton s;
        try {
            ByteBuffer b = image.bytes(SKELETON).duplicate();
            byte[] bytes = new byte[b.remaining()];
            b.get(bytes);
            s = skeleton(bytes);
        } catch (IOException | RuntimeException e) {
            throw failed(image.name(), e.getMessage(), e);
        }
        Rows v = new Rows(image.floats(V));
        Rows e = new Rows(image.floats(E));
        Rows n = new Rows(image.floats(N));
        int sets = s.sets().size();
        if (s.paths() <= 0 || v.rows() != sets * grid.size() || e.rows() != sets * grid.primaryCount() || n.rows() != e.rows()
                || sets > 0 && (v.width() != s.paths() || e.width() != s.paths())) {
            throw failed(image.name(), "its rows do not fit the run's grid (" + grid.size() + " dates, " + grid.primaryCount() + " primary) and "
                    + s.paths() + " paths", null);
        }
        return ExposureBook.of(grid, s.paths(), s.runId(), s.batchId(), s.sets(), s.trades(), v, e, n, s.model(), "kept",
                s.failed() == 0 ? Map.of() : Map.of(CcrDay.FAILED_TRADES, s.failed()));
    }

    /** The bytes the image's skeleton takes on the heap once read (the matrices are the host's mapped pages). */
    static long heapBytes(ExposureBook b) {
        return 4096L + 600L * b.trades().size() + 400L * b.sets().size();
    }

    private record Skeleton(int paths, String runId, String batchId, ExposureMath.Model model, List<ExposureBook.SetInfo> sets,
            List<ExposureBook.TradeInfo> trades, int failed) {}

    private static byte[] skeleton(ExposureBook b) throws EngineException {
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        try (DataOutputStream o = new DataOutputStream(bytes)) {
            o.writeInt(FORMAT);
            o.writeInt(b.paths());
            text(o, b.runId());
            text(o, b.batchId());
            o.writeUTF(b.model().text());
            o.writeInt(CcrDay.failedTrades(b));
            o.writeInt(b.sets().size());
            for (ExposureBook.SetInfo s : b.sets()) {
                text(o, s.id());
                text(o, s.counterparty());
                text(o, s.legalEntity());
                CsaTerms c = s.csa() == null ? CsaTerms.NONE : s.csa();
                text(o, c.csaId());
                o.writeDouble(c.thThem());
                o.writeDouble(c.thUs());
                o.writeDouble(c.mtaThem());
                o.writeDouble(c.mtaUs());
                o.writeDouble(c.ia());
                o.writeDouble(c.rounding());
                o.writeInt(c.mporDays());
                o.writeInt(c.frequencyDays());
                o.writeBoolean(c.margined());
                o.writeDouble(c.heldToday());
                o.writeDouble(c.imHeld());
                o.writeDouble(s.v0());
                o.writeInt(s.from());
                o.writeInt(s.to());
                o.writeDouble(s.lifeYears());
                List<String> flags = s.flags() == null ? List.of() : s.flags();
                o.writeInt(flags.size());
                for (String f : flags) {
                    text(o, f);
                }
            }
            o.writeInt(b.trades().size());
            for (ExposureBook.TradeInfo t : b.trades()) {
                text(o, t.id());
                o.writeInt(t.set());
                text(o, t.counterparty());
                text(o, t.legalEntity());
                text(o, t.desk());
                text(o, t.book());
                text(o, t.assetClass());
                text(o, t.product());
                text(o, t.sourceSystem());
                text(o, t.maturity());
                o.writeDouble(t.notional());
                o.writeDouble(t.mtm0());
                o.writeDouble(t.lifeYears());
                o.writeInt(t.attributes().size());
                for (Map.Entry<String, String> a : t.attributes().entrySet()) {
                    text(o, a.getKey());
                    text(o, a.getValue());
                }
            }
        } catch (IOException e) {
            throw failed("skeleton", e.getMessage(), e);
        }
        return bytes.toByteArray();
    }

    private static Skeleton skeleton(byte[] bytes) throws IOException {
        DataInputStream in = new DataInputStream(new java.io.ByteArrayInputStream(bytes));
        int format = in.readInt();
        if (format != FORMAT) {
            throw new IOException("its skeleton is format " + format + ", this engine reads " + FORMAT);
        }
        int paths = in.readInt();
        String runId = text(in);
        String batchId = text(in);
        ExposureMath.Model model = ExposureMath.Model.of(in.readUTF());
        int failed = in.readInt();
        int ns = in.readInt();
        List<ExposureBook.SetInfo> sets = new ArrayList<>(ns);
        for (int i = 0; i < ns; i++) {
            String id = text(in);
            String cp = text(in);
            String le = text(in);
            CsaTerms c = new CsaTerms(text(in), in.readDouble(), in.readDouble(), in.readDouble(), in.readDouble(), in.readDouble(), in.readDouble(),
                    in.readInt(), in.readInt(), in.readBoolean(), in.readDouble(), in.readDouble());
            double v0 = in.readDouble();
            int from = in.readInt();
            int to = in.readInt();
            double life = in.readDouble();
            int nf = in.readInt();
            List<String> flags = new ArrayList<>(nf);
            for (int f = 0; f < nf; f++) {
                flags.add(text(in));
            }
            sets.add(new ExposureBook.SetInfo(id, cp, le, c, v0, from, to, life, List.copyOf(flags)));
        }
        int nt = in.readInt();
        List<ExposureBook.TradeInfo> trades = new ArrayList<>(nt);
        for (int i = 0; i < nt; i++) {
            String id = text(in);
            int set = in.readInt();
            String cp = text(in);
            String le = text(in);
            String desk = text(in);
            String book = text(in);
            String asset = text(in);
            String product = text(in);
            String source = text(in);
            String maturity = text(in);
            double notional = in.readDouble();
            double mtm0 = in.readDouble();
            double life = in.readDouble();
            int na = in.readInt();
            Map<String, String> attrs = na == 0 ? Map.of() : new LinkedHashMap<>();
            for (int a = 0; a < na; a++) {
                attrs.put(text(in), text(in));
            }
            trades.add(new ExposureBook.TradeInfo(id, set, cp, le, desk, book, asset, product, source, maturity, notional, mtm0, life, attrs));
        }
        return new Skeleton(paths, runId, batchId, model, sets, trades, failed);
    }

    private static void text(DataOutputStream o, String s) throws IOException {
        o.writeBoolean(s != null);
        if (s != null) {
            o.writeUTF(s);
        }
    }

    private static String text(DataInputStream in) throws IOException {
        return in.readBoolean() ? in.readUTF() : null;
    }

    private static EngineException failed(String name, String why, Throwable cause) {
        return new EngineException("ENG-9000", EngineException.Kind.FAILED, "the kept image " + name + " could not be used: " + why, Map.of(), cause);
    }

    /**
     * float32 rows of an image as the book's vectors, read as the heap book's float32 rows are read: each value widened, a row copied as
     * zero plus the row, sums in float64 in row order. Every read goes through the host's view (a read after its lease refuses).
     */
    private record Rows(FloatVectors f) implements Vectors {
        @Override
        public int width() {
            return f.width();
        }

        @Override
        public int rows() {
            return f.rows();
        }

        @Override
        public int chunkCount() {
            return 1;
        }

        @Override
        public long bytes() {
            return (long) f.rows() * f.width() * Float.BYTES;
        }

        @Override
        public double value(int row, int j) {
            return f.value(row, j);
        }

        @Override
        public void copy(int row, double[] out) {
            java.util.Arrays.fill(out, 0, f.width(), 0.0);
            addInto(out, row);
        }

        @Override
        public void addInto(double[] acc, int row) {
            FloatBuffer r = f.row(row);
            int w = f.width();
            for (int j = 0; j < w; j++) {
                acc[j] += r.get(j);
            }
        }

        @Override
        public void addRangeInto(double[] acc, int from, int to) {
            for (int i = from; i < to; i++) {
                addInto(acc, i);
            }
        }
    }
}
