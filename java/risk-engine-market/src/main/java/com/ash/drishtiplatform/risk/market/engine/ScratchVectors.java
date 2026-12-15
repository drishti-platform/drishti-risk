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

import com.ash.drishtiplatform.api.engine.DoubleVectors;
import com.ash.drishtiplatform.risk.kernel.vector.RowStore;
import java.nio.DoubleBuffer;

/**
 * The host's float64 rows as the book's vectors: every read through the host's view (a read after its lease ended refuses). A row is read
 * as stored, bit for bit ({@code -0.0} stays: {@link #copy} and {@link #read} are the bits, as {@code VectorStore.copy} is); a sum adds
 * the rows one by one in the order asked, each into {@code acc[j] += row[j]}, the arithmetic of the heap store.
 */
final class ScratchVectors implements RowStore.Cuttable {

    private final DoubleVectors v;
    private final ThreadLocal<double[]> row;

    ScratchVectors(DoubleVectors v) {
        this.v = v;
        this.row = ThreadLocal.withInitial(() -> new double[v.width()]);
    }

    @Override public int width() { return v.width(); }
    @Override public int rows() { return v.rows(); }
    @Override public int chunkCount() { return MarketImage.pieces(v.rows(), v.width(), Double.BYTES); }
    @Override public long bytes() { return (long) v.rows() * v.width() * Double.BYTES; }
    @Override public double value(int r, int j) { return v.value(r, j); }

    @Override
    public void copy(int r, double[] out) {
        v.row(r).get(0, out, 0, v.width());
    }

    @Override
    public void read(int r, double[] out) {
        copy(r, out);
    }

    @Override
    public void addInto(double[] acc, int r) {
        double[] x = row.get();
        copy(r, x);
        for (int j = 0; j < x.length; j++) {
            acc[j] += x[j];
        }
    }

    @Override
    public void addRangeInto(double[] acc, int from, int to) {
        double[] x = row.get();
        int w = x.length;
        for (int r = from; r < to; r++) {
            DoubleBuffer b = v.row(r);
            b.get(0, x, 0, w);
            for (int j = 0; j < w; j++) {
                acc[j] += x[j];
            }
        }
    }

}
