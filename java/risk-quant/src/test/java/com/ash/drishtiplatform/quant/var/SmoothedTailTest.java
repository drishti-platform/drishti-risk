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
package com.ash.drishtiplatform.quant.var;

import com.ash.drishtiplatform.quant.var.Backtest;
import com.ash.drishtiplatform.quant.var.VarCalc;
import com.ash.drishtiplatform.quant.var.VarLens;
import com.ash.drishtiplatform.quant.var.VarMath;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.within;

import com.ash.drishtiplatform.quant.var.VarMath.RankRule;
import java.util.List;
import java.util.Random;
import org.junit.jupiter.api.Test;

/**
 * The smoothed tail rule (VAR_GUIDE.md section 18): weights lambda^j over the {@link VarMath#TAIL_WINDOW} days ending at the VaR day, the eight
 * hand cases, the bounds, additivity of the components, the two-row backtest, and the unchanged default path.
 */
class SmoothedTailTest {

    /** A scenario vector of {@code n} values: P&L = minus the loss, the given losses at ranks 1.. (worst first), every other scenario a gain. */
    private static double[] book(int n, double... tailLosses) {
        double[] v = new double[n];
        Random r = new Random(7);
        for (int i = 0; i < n; i++) {
            v[i] = 1 + r.nextInt(1000) / 10.0;                 // gains, all above any tail
        }
        int[] slot = new int[tailLosses.length];
        for (int i = 0; i < slot.length; i++) {
            slot[i] = (i * 97 + 13) % n;                         // distinct scenarios in a scrambled order
            v[slot[i]] = -tailLosses[i];
        }
        return v;
    }

    private static double s(double[] v, double alpha, double decay) {
        return VarMath.var(v, alpha, RankRule.SMOOTHED, decay);
    }

    @Test
    void case1TheSixTailDaysWeighted() {
        double[] v = book(509, 100, 90, 80, 70, 60, 50);
        assertThat(s(v, 0.99, 0.5)).isCloseTo(3720.0 / 63, within(1e-12));
        assertThat(VarMath.var(v, 0.99)).isEqualTo(50);
        assertThat(VarMath.tailWeights(509, 0.99, 0.5)).containsExactly(32 / 63.0, 16 / 63.0, 8 / 63.0, 4 / 63.0, 2 / 63.0, 1 / 63.0);
    }

    @Test
    void case2AllTiedIsExactlyThatLoss() {
        assertThat(s(book(509, 50, 50, 50, 50, 50, 50), 0.99, 0.5)).isEqualTo(50);
    }

    @Test
    void case3OneRankIsTheWorstDayForAnyDecay() {
        double[] v = book(50, 77);
        for (double l : new double[] {0.2, 0.5, 0.8}) {
            assertThat(s(v, 0.99, l)).isEqualTo(77).isEqualTo(VarMath.var(v, 0.99));
        }
    }

    @Test
    void case4FewerThanSixTermsRenormalised() {
        assertThat(s(book(250, 40, 30, 20), 0.99, 0.5)).isCloseTo(180.0 / 7, within(1e-12));
    }

    @Test
    void case5OnlySixRanksCountWhateverIsDeeper() {
        double[] v = book(509, 1e6, 1e6, 1e6, 1e6, 1e6, 1e6, 1e6, 60, 50, 40, 30, 20, 10);
        assertThat(VarMath.rank(509, 0.975)).isEqualTo(13);
        assertThat(s(v, 0.975, 0.5)).isCloseTo(1200.0 / 63, within(1e-12));
    }

    @Test
    void case6SlowestDecay() {
        assertThat(s(book(509, 100, 90, 80, 70, 60, 50), 0.99, 0.2)).isCloseTo(65.616 / 1.24992, within(1e-9));
    }

    @Test
    void case7FastestDecay() {
        assertThat(s(book(509, 100, 90, 80, 70, 60, 50), 0.99, 0.8)).isCloseTo(253.392 / 3.68928, within(1e-9));
    }

    @Test
    void case8TheComponentsAddUpExactly() {
        double[] a = {30, 20, 50, 40, 10, 25};
        double[] b = {70, 70, 30, 30, 50, 25};
        double[] total = book(509, 100, 90, 80, 70, 60, 50);
        double[] pa = new double[509];
        double[] pb = new double[509];
        for (int i = 0; i < 6; i++) {
            int slot = (i * 97 + 13) % 509;
            pa[slot] = -a[i];
            pb[slot] = -b[i];
        }
        VarCalc calc = new VarCalc(0.99, 0.975, RankRule.SMOOTHED, 5, true, 0.5);
        VarCalc.Measures m = calc.measures(total);
        assertThat(m.component(pa)).isCloseTo(1550.0 / 63, within(1e-9));
        assertThat(m.component(pb)).isCloseTo(2170.0 / 63, within(1e-9));
        assertThat(m.component(pa) + m.component(pb)).isCloseTo(m.var(), within(m.var() * 1e-9));
        assertThat(m.var()).isCloseTo(3720.0 / 63, within(1e-12));
        assertThat(m.scale()).isEqualTo(1.0);
        List<VarCalc.Contribution> parts = calc.contributions(total, m, List.of(new VarCalc.Part("A", "A", "x", pa, 1), new VarCalc.Part("B", "B", "x", pb, 1)));
        assertThat(parts.get(0).componentVar() + parts.get(1).componentVar()).isCloseTo(m.var(), within(m.var() * 1e-9));
    }

    @Test
    void theDecayIsRejectedOutsideItsBoundsNeverClamped() {
        double[] v = book(509, 100, 90, 80, 70, 60, 50);
        for (double bad : new double[] {0.19, 0.81, Double.NaN, 0.0, 1.0, -0.5}) {
            assertThatThrownBy(() -> s(v, 0.99, bad)).isInstanceOf(IllegalArgumentException.class).hasMessageContaining("0.2").hasMessageContaining("0.8");
            assertThatThrownBy(() -> new VarCalc(0.99, 0.975, RankRule.SMOOTHED, 5, true, bad)).isInstanceOf(IllegalArgumentException.class);
        }
        assertThat(s(v, 0.99, 0.2)).isGreaterThan(0);
        assertThat(s(v, 0.99, 0.8)).isGreaterThan(0);
    }

    @Test
    void neverBelowTheKthWorstAndEmptyIsZero() {
        Random r = new Random(11);
        for (int t = 0; t < 200; t++) {
            int n = 20 + r.nextInt(600);
            double[] v = new double[n];
            for (int i = 0; i < n; i++) {
                v[i] = Math.round(r.nextGaussian() * 50) / 2.0;      // plenty of ties
            }
            double alpha = t % 2 == 0 ? 0.99 : 0.975;
            double decay = 0.2 + 0.05 * (t % 13);
            double fast = s(v, alpha, decay);
            assertThat(fast).isEqualTo(VarMath.var(v, VarMath.order(v), alpha, RankRule.SMOOTHED, decay));          // the selection path = the full order, to the bit
            assertThat(fast).isGreaterThanOrEqualTo(VarMath.var(v, alpha) - 1e-12);
        }
        assertThat(s(new double[0], 0.99, 0.5)).isEqualTo(0);
    }

    @Test
    void theDefaultPathIsBitForBitTheKthWorst() {
        Random r = new Random(3);
        for (int t = 0; t < 100; t++) {
            double[] v = new double[100 + r.nextInt(500)];
            for (int i = 0; i < v.length; i++) {
                v[i] = r.nextGaussian() * 1000;
            }
            int[] o = VarMath.order(v);
            int k = VarMath.rank(v.length, 0.99);
            assertThat(Double.doubleToLongBits(VarMath.var(v, 0.99))).isEqualTo(Double.doubleToLongBits(-v[o[k - 1]]));
            assertThat(Double.doubleToLongBits(VarCalc.defaults().measures(v).var())).isEqualTo(Double.doubleToLongBits(-v[o[k - 1]]));
            assertThat(VarCalc.defaults().measures(v).tailWeights()).isNull();
        }
    }

    @Test
    void theBacktestHasTwoRowsAndTheSmoothedOneNoMoreExceptions() {
        Random r = new Random(5);
        int days = 300;
        double[][] vecs = new double[days][];
        double[] pnl = new double[days];
        for (int d = 0; d < days; d++) {
            double[] v = new double[250];
            for (int i = 0; i < v.length; i++) {
                v[i] = r.nextGaussian() * 100;
            }
            vecs[d] = v;
            pnl[d] = r.nextGaussian() * 110;
        }
        List<Backtest.Row> rows = Backtest.rows(pnl, vecs, 0.99, 0.5);
        assertThat(rows).extracting(Backtest.Row::label).containsExactly("Standard (official)", "Smoothed");
        assertThat(rows.get(0).indicative()).isFalse();
        assertThat(rows.get(1).indicative()).isTrue();
        assertThat(rows.get(1).test().exceptions()).isLessThanOrEqualTo(rows.get(0).test().exceptions());
    }

    @Test
    void aLensCarriesTheRuleWithItsOwnCacheKey() {
        VarLens std = VarLens.oneDay(0.99, 0.975);
        VarLens sm = std.withTailDecay(0.5);
        assertThat(std.smoothed()).isFalse();
        assertThat(sm.smoothed()).isTrue();
        assertThat(sm.key()).isNotEqualTo(std.key()).contains("SMOOTHED");
        assertThat(sm.withTailDecay(0.6).key()).isNotEqualTo(sm.key());
        double[] v = book(509, 100, 90, 80, 70, 60, 50);
        VarCalc.Measures m = sm.measures(VarCalc.defaults(), v, sm.apply(v));
        assertThat(m.var()).isCloseTo(3720.0 / 63, within(1e-12));
        assertThat(std.measures(VarCalc.defaults(), v, v).var()).isEqualTo(50);
        assertThatThrownBy(() -> std.withTailDecay(0.9)).isInstanceOf(IllegalArgumentException.class);
        double[] ten = VarLens.scaled(v, 1);
        assertThat(new VarLens(10, VarLens.Method.SQRT, 0.99, 0.975, false, 0.5).measures(VarCalc.defaults(), v, ten).var())
                .isCloseTo(3720.0 / 63 * VarLens.SQRT10, within(1e-9));
    }
}
