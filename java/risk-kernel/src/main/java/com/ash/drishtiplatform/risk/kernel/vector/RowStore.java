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
package com.ash.drishtiplatform.risk.kernel.vector;

/**
 * Where a book gathers its rows before it knows their final order: {@link VectorStore.Builder} (float64 chunks on the heap) or a host's
 * scratch rows (a file the host owns). Rows are added in the order they arrive; {@link #ordered} then gives the same rows in the
 * hierarchy's order as one {@link Vectors}, read by every sum of the build. Both give the same bits: a sum adds rows one by one, in row
 * order, from zero.
 */
public interface RowStore {

    /** Every row's length. */
    int width();

    /** The rows added so far. */
    int rows();

    /** Adds a row ({@code values[0..length)}, the rest of the width NaN); returns its ordinal. */
    int add(double[] values, int length);

    /**
     * The rows in the order {@code order} names (row {@code i} of the result is row {@code order[i]} added), or as added when
     * {@code sorted}. Called once, at the end of the build; the store is read through the result only.
     */
    Vectors ordered(int[] order, boolean sorted);

    /** Releases what the store holds (its scratch rows); the heap store holds nothing to release. */
    default void close() {
    }

    /**
     * Rows a sum may cut anywhere (as a {@link VectorStore} or a {@link MappedMatrix}'s): the many-set sums ({@link MultiSums}) treat them
     * so, whatever the memory the rows are in.
     */
    interface Cuttable extends Vectors {
    }
}
