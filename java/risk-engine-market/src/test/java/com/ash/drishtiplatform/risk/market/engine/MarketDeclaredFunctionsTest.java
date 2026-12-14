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

import com.ash.drishtiplatform.api.engine.DoubleVectors;
import com.ash.drishtiplatform.api.engine.Lease;
import com.ash.drishtiplatform.api.engine.RowSet;
import com.ash.drishtiplatform.api.engine.VectorViews;
import com.ash.drishtiplatform.api.engine.tck.Cases;
import com.ash.drishtiplatform.api.engine.tck.KitHost;
import com.ash.drishtiplatform.api.engine.tck.RachanaEl;
import com.ash.drishtiplatform.quant.var.VarCalc;
import com.ash.drishtiplatform.quant.var.VarMath;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.DoubleBuffer;
import java.nio.file.Path;
import java.util.List;
import java.util.SplittableRandom;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * The market engine's declared functions (M5, specification 19.7): {@code scenario-pnl}, {@code var} and {@code es} over a session of the
 * kit's own data. The figures equal Drishti Quant's on the vector the same {@code addInto} builds, bit for bit; a merge of three
 * contiguous parts equals the whole within the kit's tolerance.
 */
class MarketDeclaredFunctionsTest {

    static final int WIDTH = 509;
    static final int ROWS = 40;

    @TempDir
    Path work;

    private static DoubleVectors data() {
        DoubleBuffer b = ByteBuffer.allocateDirect(8 * ROWS * WIDTH).order(ByteOrder.nativeOrder()).asDoubleBuffer();
        SplittableRandom r = new SplittableRandom(19L);
        for (int i = 0; i < ROWS * WIDTH; i++) {
            b.put(r.nextDouble(-1_000, 1_000));
        }
        b.clear();
        return VectorViews.doubles(b, WIDTH, Lease.FOREVER);
    }

    @Test
    void varAndEsEqualDrishtiQuantOnTheSummedVectorBitForBit() throws Exception {
        KitHost host = new KitHost(KitHost.of(MarketRiskEngine.class), work, new RachanaEl());
        Cases.Case c = MarketBookReservationTest.given(host, "heap", 20, null);
        try (KitHost.Opened o = host.open(c, MarketBookReservationTest.variation(0))) {
            MarketSession s = (MarketSession) o.session();
            DoubleVectors v = data();
            RowSet all = RowSet.all(ROWS);
            double[] acc = new double[WIDTH];
            v.addInto(acc, all);
            assertThat(s.scenarioPnl(v, all)).containsExactly(acc);
            VarCalc calc = ((MarketRiskEngine) o.engine()).options().calc();
            for (double confidence : new double[] {0.95, 0.975, 0.99}) {
                assertThat(Double.doubleToRawLongBits(s.var(v, all, confidence)))
                        .isEqualTo(Double.doubleToRawLongBits(VarMath.var(acc, confidence, calc.rule(), calc.decay())));
                assertThat(Double.doubleToRawLongBits(s.es(v, all, confidence))).isEqualTo(Double.doubleToRawLongBits(VarMath.es(acc, confidence)));
            }
        }
    }

    @Test
    void aMergeOfThreeContiguousPartsEqualsTheWholeWithinTheKitTolerance() throws Exception {
        KitHost host = new KitHost(KitHost.of(MarketRiskEngine.class), work, new RachanaEl());
        Cases.Case c = MarketBookReservationTest.given(host, "heap", 20, null);
        try (KitHost.Opened o = host.open(c, MarketBookReservationTest.variation(0))) {
            MarketSession s = (MarketSession) o.session();
            DoubleVectors v = data();
            double[] whole = s.scenarioPnl(v, RowSet.all(ROWS));
            double[] merged = s.mergeScenarioPnl(List.of(s.scenarioPnl(v, RowSet.range(0, 13)), s.scenarioPnl(v, RowSet.range(13, 27)),
                    s.scenarioPnl(v, RowSet.range(27, ROWS))));
            double max = 0;
            for (double x : whole) {
                max = Math.max(max, Math.abs(x));
            }
            for (int j = 0; j < WIDTH; j++) {
                assertThat(Math.abs(merged[j] - whole[j])).as("scenario " + j).isLessThanOrEqualTo(1e-12 * 4 * Math.max(max, 1e-300));
            }
        }
    }
}
