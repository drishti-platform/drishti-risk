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
import com.ash.drishtiplatform.api.engine.EngineException;
import com.ash.drishtiplatform.api.engine.Scratch;
import com.ash.drishtiplatform.risk.kernel.vector.PermutedVectors;
import com.ash.drishtiplatform.risk.kernel.vector.RowStore;
import com.ash.drishtiplatform.risk.kernel.vector.Vectors;

/**
 * A book's rows in the host's scratch ({@link Scratch}): added as they arrive, read in place in the hierarchy's order by a permuted view
 * (the rows are never copied again); nothing of them is on the heap. The host ends the scratch when the image builder returns.
 */
final class ScratchStore implements RowStore {

    private final Scratch scratch;

    ScratchStore(Scratch scratch) {
        this.scratch = scratch;
    }

    @Override
    public int width() {
        return scratch.width();
    }

    @Override
    public int rows() {
        return scratch.rows();
    }

    @Override
    public int add(double[] values, int length) {
        try {
            return scratch.add(values, length);
        } catch (EngineException e) {
            throw new MarketImage.Refused(e);                          // the host's disk bound: the session turns it back into ENG-5003
        }
    }

    @Override
    public Vectors ordered(int[] order, boolean sorted) {
        try {
            DoubleVectors v = scratch.finish();
            Vectors rows = new ScratchVectors(v);
            return sorted ? rows : new PermutedVectors(rows, order);
        } catch (EngineException e) {
            throw new MarketImage.Refused(e);
        }
    }

    @Override
    public void close() {
        scratch.close();
    }
}
