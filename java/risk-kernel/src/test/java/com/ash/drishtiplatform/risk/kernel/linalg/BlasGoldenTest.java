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
package com.ash.drishtiplatform.risk.kernel.linalg;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStreamWriter;
import java.io.Writer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.zip.GZIPInputStream;
import java.util.zip.GZIPOutputStream;
import com.ash.drishtiplatform.math.spi.ArrayBlas;
import com.ash.drishtiplatform.math.spi.DrishtiMath;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.Test;

/**
 * The golden vectors of the BLAS seam (M4): the output of every routine, bit for bit, as the Java path computed it before the seam moved to
 * drishti-math (recorded from the risk kernel's own JavaBlas and NativeBlas, since deleted) ({@code golden/blas-java.txt.gz}), and what the bundled OpenBLAS gave ({@code golden/blas-native.txt.gz}, checked to the parity bound,
 * a relative 1e-12 of the largest value, never to the bit: the bits of a native kernel follow the machine's CPU).
 * The Java vectors must match exactly: moved measures stay bit for bit.
 *
 * <p>Recording (only when the seam's implementation is to change): {@code -Ddrishti.golden.record=<folder>}.
 */
class BlasGoldenTest {
    static final double TOLERANCE = 1e-12;
    private static final String RECORD = System.getProperty("drishti.golden.record");

    @Test
    void javaPathMatchesTheRecordedVectorsBitForBit() throws IOException {
        Map<String, double[]> got = cases(DrishtiMath.javaArrayBlas());
        if (RECORD != null) {
            write(Path.of(RECORD, "blas-java.txt.gz"), got);
        }
        Map<String, double[]> want = read("/golden/blas-java.txt.gz");
        assertThat(got.keySet()).containsExactlyElementsOf(want.keySet());
        for (Map.Entry<String, double[]> e : want.entrySet()) {
            double[] g = got.get(e.getKey());
            assertThat(g.length).as(e.getKey()).isEqualTo(e.getValue().length);
            for (int i = 0; i < g.length; i++) {
                assertThat(Double.doubleToRawLongBits(g[i])).as(e.getKey() + "[" + i + "]").isEqualTo(Double.doubleToRawLongBits(e.getValue()[i]));
            }
        }
    }

    @Test
    void nativePathMatchesTheRecordedVectorsToTheParityBound() throws IOException {
        ArrayBlas nb = NativeForTest.orNull();
        Assumptions.assumeTrue(nb != null, "the bundled OpenBLAS cannot load here");
        Map<String, double[]> got = cases(nb);
        if (RECORD != null) {
            write(Path.of(RECORD, "blas-native.txt.gz"), got);
        }
        for (String resource : new String[] {"/golden/blas-java.txt.gz", "/golden/blas-native.txt.gz"}) {
            Map<String, double[]> want = read(resource);
            for (Map.Entry<String, double[]> e : want.entrySet()) {
                double scale = 0;
                for (double w : e.getValue()) {
                    scale = Math.max(scale, Math.abs(w));
                }
                double[] g = got.get(e.getKey());
                for (int i = 0; i < g.length; i++) {
                    assertThat(Math.abs(g[i] - e.getValue()[i])).as(resource + " " + e.getKey() + "[" + i + "]")
                            .isLessThanOrEqualTo(TOLERANCE * Math.max(scale, Double.MIN_NORMAL));
                }
            }
        }
    }

    // ---- the cases ---------------------------------------------------------------------------------------------------------------

    static Map<String, double[]> cases(ArrayBlas la) {
        Map<String, double[]> out = new LinkedHashMap<>();
        int[][] shapes = {{1, 1, 1}, {3, 5, 4}, {9, 13, 17}, {31, 33, 7}, {20, 7, 30}, {2, 30, 3}, {16, 16, 16}};
        int seed = 100;
        for (int[] s : shapes) {
            int m = s[0];
            int n = s[1];
            int k = s[2];
            for (int t = 0; t < 4; t++) {
                boolean ta = (t & 1) != 0;
                boolean tb = (t & 2) != 0;
                for (double[] ab : new double[][] {{1, 0}, {0.75, 0.5}}) {
                    double[] a = fill(m * k, seed++);
                    double[] b = fill(k * n, seed++);
                    double[] c = fill(m * n, seed++);
                    la.dgemm(ta, tb, m, n, k, ab[0], a, 0, ta ? k : m, b, 0, tb ? n : k, ab[1], c, 0, m);
                    out.put("dgemm " + m + "x" + n + "x" + k + " ta=" + ta + " tb=" + tb + " alpha=" + ab[0] + " beta=" + ab[1], c);
                }
            }
            double[] a = fill(m * n, seed++);
            for (boolean trans : new boolean[] {false, true}) {
                for (double beta : new double[] {0, 0.5, 1}) {
                    double[] x = fill(trans ? m : n, seed++);
                    double[] y = fill(trans ? n : m, seed++);
                    la.dgemv(trans, m, n, 1.5, a, 0, m, x, 0, beta, y, 0);
                    out.put("dgemv " + m + "x" + n + " trans=" + trans + " beta=" + beta, y);
                }
            }
        }
        {   // operands at offsets inside larger arrays, leading dimensions above the row counts
            int m = 9;
            int n = 13;
            int k = 17;
            for (int t = 0; t < 4; t++) {
                boolean ta = (t & 1) != 0;
                boolean tb = (t & 2) != 0;
                int lda = (ta ? k : m) + 2;
                int ldb = (tb ? n : k) + 3;
                int ldc = m + 1;
                double[] a = fill(3 + lda * (ta ? m : k), seed++);
                double[] b = fill(5 + ldb * (tb ? k : n), seed++);
                double[] c = fill(2 + ldc * n, seed++);
                la.dgemm(ta, tb, m, n, k, -0.5, a, 3, lda, b, 5, ldb, 2.0, c, 2, ldc);
                out.put("dgemm offsets ta=" + ta + " tb=" + tb, c);
            }
            double[] a = fill(4 + (m + 2) * n, seed++);
            double[] x = fill(6 + n, seed++);
            double[] y = fill(1 + m, seed++);
            la.dgemv(false, m, n, 0.5, a, 4, m + 2, x, 6, 2.0, y, 1);
            out.put("dgemv offsets", y);
        }
        for (int n : new int[] {1, 7, 100, 1000}) {
            double[] x = fill(n + 3, seed++);
            double[] y = fill(n + 5, seed++);
            out.put("ddot " + n, new double[] {la.ddot(n, x, 3, y, 5)});
            double[] z = fill(n + 5, seed++);
            la.daxpy(n, -1.25, x, 3, z, 5);
            out.put("daxpy " + n, z);
        }
        return out;
    }

    /** Values of several magnitudes from a fixed xorshift stream, the same on every run and every machine. */
    static double[] fill(int n, int seed) {
        double[] v = new double[n];
        long s = 0x9E3779B97F4A7C15L * seed;
        for (int i = 0; i < n; i++) {
            s ^= s << 13;
            s ^= s >>> 7;
            s ^= s << 17;
            v[i] = ((s >>> 11) * 0x1.0p-53 - 0.5) * Math.pow(10, i % 5);
        }
        return v;
    }

    // ---- the file: one line per case, "name<TAB>hex bits, space separated", gzip ----------------------------------------------------

    static void write(Path file, Map<String, double[]> cases) throws IOException {
        Files.createDirectories(file.getParent());
        try (Writer w = new OutputStreamWriter(new GZIPOutputStream(Files.newOutputStream(file)), StandardCharsets.UTF_8)) {
            for (Map.Entry<String, double[]> e : cases.entrySet()) {
                StringBuilder b = new StringBuilder(e.getKey()).append('\t');
                for (int i = 0; i < e.getValue().length; i++) {
                    b.append(i == 0 ? "" : " ").append(Long.toHexString(Double.doubleToRawLongBits(e.getValue()[i])));
                }
                w.write(b.append('\n').toString());
            }
        }
    }

    static Map<String, double[]> read(String resource) throws IOException {
        Map<String, double[]> out = new LinkedHashMap<>();
        try (InputStream in = BlasGoldenTest.class.getResourceAsStream(resource)) {
            assertThat(in).as(resource).isNotNull();
            try (BufferedReader r = new BufferedReader(new InputStreamReader(new GZIPInputStream(in), StandardCharsets.UTF_8))) {
                for (String line = r.readLine(); line != null; line = r.readLine()) {
                    int tab = line.indexOf('\t');
                    String[] hex = line.substring(tab + 1).split(" ");
                    double[] v = new double[hex.length];
                    for (int i = 0; i < v.length; i++) {
                        v[i] = Double.longBitsToDouble(Long.parseUnsignedLong(hex[i], 16));
                    }
                    out.put(line.substring(0, tab), v);
                }
            }
        }
        return out;
    }
}
