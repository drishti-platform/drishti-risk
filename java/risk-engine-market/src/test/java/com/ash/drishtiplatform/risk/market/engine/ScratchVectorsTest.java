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

import static org.assertj.core.api.Assertions.assertThat;

import com.ash.drishtiplatform.api.engine.Scratch;
import com.ash.drishtiplatform.api.engine.host.KeptImages;
import com.ash.drishtiplatform.api.engine.host.ImageFile;
import com.ash.drishtiplatform.risk.kernel.vector.PermutedVectors;
import com.ash.drishtiplatform.risk.kernel.vector.VectorStore;
import com.ash.drishtiplatform.risk.kernel.vector.Vectors;
import java.nio.file.Path;
import java.util.SplittableRandom;
import java.util.concurrent.atomic.AtomicLong;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * The scratch rows read as the book's vectors give the bits the heap store gives: {@code copy} and {@code read} exactly (negative zero
 * stays), {@code addInto} and {@code addRangeInto} row by row in order, on a view cut into pieces and permuted.
 */
class ScratchVectorsTest {

    static final int W = 61;
    static final int N = 700;

    @TempDir
    Path dir;

    @Test
    void theScratchViewAndItsPermutationAreTheHeapStoreBitForBit() throws Exception {
        SplittableRandom r = new SplittableRandom(11);
        VectorStore.Builder heap = new VectorStore.Builder(W, 65_536, Long.MAX_VALUE);
        double[][] rows = new double[N][W];
        for (int i = 0; i < N; i++) {
            for (int j = 0; j < W; j++) {
                rows[i][j] = (r.nextDouble() - 0.5) * Math.pow(10, r.nextInt(12));
            }
            rows[i][0] = i % 3 == 0 ? -0.0 : rows[i][0];
            rows[i][1] = i % 17 == 0 ? Double.longBitsToDouble(0x7ff8_0000_0000_0001L) : rows[i][1];
            heap.add(rows[i], W);
        }
        int[] order = new int[N];
        for (int i = 0; i < N; i++) {
            order[i] = (int) ((i * 31L) % N);
        }
        Vectors want = heap.permuted(order);
        Path f = dir.resolve("a.kept");
        double[][] results = new double[8][];
        ImageFile.write(f, java.util.Map.of("digest", "d"), w -> {
            Scratch s = w.scratch("rows", W);
            for (double[] row : rows) {
                s.add(row, W);
            }
            Vectors got = new PermutedVectors(new ScratchVectors(s.finish()), order);
            assertThat(got.rows()).isEqualTo(N);
            double[] a = new double[W];
            double[] b = new double[W];
            for (int i = 0; i < N; i++) {
                want.copy(i, a);
                got.copy(i, b);
                assertThat(bits(b)).as("copy of row %d", i).containsExactly(bits(a));
                want.read(i, a);
                got.read(i, b);
                assertThat(bits(b)).as("read of row %d", i).containsExactly(bits(a));
            }
            double[] x = new double[W];
            double[] y = new double[W];
            for (int[] range : new int[][] {{0, N}, {5, 6}, {10, 400}, {399, 700}, {0, 1}}) {
                java.util.Arrays.fill(x, 0.0);
                java.util.Arrays.fill(y, 0.0);
                want.addRangeInto(x, range[0], range[1]);
                got.addRangeInto(y, range[0], range[1]);
                assertThat(bits(y)).as("sum of rows %d to %d", range[0], range[1]).containsExactly(bits(x));
            }
            java.util.Arrays.fill(x, 0.0);
            java.util.Arrays.fill(y, 0.0);
            for (int i : new int[] {3, 4, 9, 500}) {
                want.addInto(x, i);
                got.addInto(y, i);
            }
            assertThat(bits(y)).containsExactly(bits(x));
            assertThat(got.value(7, 1)).isEqualTo(want.value(7, 1));
        }, true, KeptImages.Mapper.JDK, KeptImages.Room.FREE_SPACE, new AtomicLong(), 8L * W * 100);        // pieces of 100 rows
    }

    private static long[] bits(double[] d) {
        long[] out = new long[d.length];
        for (int i = 0; i < d.length; i++) {
            out[i] = Double.doubleToRawLongBits(d[i]);
        }
        return out;
    }
}
