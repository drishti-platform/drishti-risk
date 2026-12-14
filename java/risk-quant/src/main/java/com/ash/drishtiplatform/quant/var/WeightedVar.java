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

import com.ash.drishtiplatform.math.core.MathException;
import com.ash.drishtiplatform.math.core.Reduce;
import com.ash.drishtiplatform.math.core.Sorting;
import com.ash.drishtiplatform.math.core.Vec;

/**
 * Weighted-scenario value-at-risk and expected shortfall, age weights and volatility scaling, absorbed from Drishti Math's former
 * {@code quant.risk.Var} (the functions with no twin in {@link VarMath}). Profit is positive and loss is negative in the input; the
 * results are losses, so a positive number is money at risk. The confidence level {@code c} lies in (0, 1). A NaN in the input is refused
 * in words, because a loss measure of data with a hole has no meaning.
 */
public final class WeightedVar {

    private WeightedVar() {
    }

    private static double level(double c) {
        if (!(c > 0 && c < 1)) {
            throw new MathException("the confidence level must lie in (0, 1): " + c);
        }
        return c;
    }

    private static void refuseNaN(Vec x, String what) {
        for (int i = 0; i < x.length(); i++) {
            double v = x.get(i);
            if (v != v) {
                throw new MathException(what + " contains NaN at " + i + ": a loss measure of data with a hole is refused");
            }
        }
    }


    private static double[] checkedWeights(Vec pnl, Vec weights) {
        if (weights.length() != pnl.length() || pnl.length() < 1) {
            throw new MathException("one weight per scenario is needed: " + weights.length() + " weights, " + pnl.length() + " scenarios");
        }
        refuseNaN(pnl, "the profit and loss");
        double[] w = weights.toArray();
        for (int i = 0; i < w.length; i++) {
            if (!(w[i] >= 0) || Double.isInfinite(w[i])) {
                throw new MathException("a scenario weight must be finite and not negative: " + w[i] + " at " + i);
            }
        }
        if (!(Reduce.sum(Vec.of(w)) > 0)) {
            throw new MathException("the scenario weights sum to zero");
        }
        return w;
    }

    /** Index in the order of the first scenario whose cumulative weight reaches the tail mass, and the cumulative weight before it. */
    private static double[] weightedTail(double[] w, int[] order, double mass) {
        double cum = 0;
        for (int p = 0; p < order.length; p++) {
            double before = cum;
            cum += w[order[p]];
            if (cum >= mass - 1e-12 * mass) {
                return new double[] {p, before};
            }
        }
        return new double[] {order.length - 1, cum - w[order[order.length - 1]]};
    }

    /**
     * The value-at-risk of weighted scenarios: the loss of the first scenario, from the worst, whose cumulative weight reaches the tail mass
     * {@code (1 - c)} of the total weight. With equal weights it is the kth-worst value of the unweighted historical VaR. Weights from {@link #ageWeights}
     * give an age-weighted measure; weights concentrated on a region give a tail-weighted one.
     */
    public static double weightedValueAtRisk(Vec pnl, Vec weights, double c) {
        double[] w = checkedWeights(pnl, weights);
        int[] order = Sorting.argsort(pnl);
        double mass = (1 - level(c)) * Reduce.sum(Vec.of(w));
        return -pnl.get(order[(int) weightedTail(w, order, mass)[0]]);
    }

    /**
     * The expected shortfall of weighted scenarios: the weighted mean loss over the tail of mass {@code (1 - c)} of the total weight, the
     * scenario that straddles the boundary counted for the part of its weight inside. With equal weights it is the fractional expected shortfall.
     */
    public static double weightedExpectedShortfall(Vec pnl, Vec weights, double c) {
        double[] w = checkedWeights(pnl, weights);
        int[] order = Sorting.argsort(pnl);
        double mass = (1 - level(c)) * Reduce.sum(Vec.of(w));
        double[] at = weightedTail(w, order, mass);
        int j = (int) at[0];
        double[] prod = new double[j + 1];
        for (int p = 0; p < j; p++) {
            prod[p] = w[order[p]] * pnl.get(order[p]);
        }
        double part = Math.min(Math.max(mass - at[1], 0), w[order[j]]);
        prod[j] = part * pnl.get(order[j]);
        return -Reduce.sum(Vec.of(prod)) / mass;
    }

    /**
     * Exponentially decaying weights for {@code n} scenarios in time order (index 0 the oldest, {@code n - 1} the newest):
     * {@code w[i] = lambda^(n-1-i) (1 - lambda) / (1 - lambda^n)}, summing to 1. {@code lambda = 1} gives equal weights.
     */
    public static double[] ageWeights(int n, double lambda) {
        if (n < 1 || !(lambda > 0 && lambda <= 1)) {
            throw new MathException("age weights need n >= 1 and a decay in (0, 1]: " + n + ", " + lambda);
        }
        double[] w = new double[n];
        if (lambda == 1) {
            java.util.Arrays.fill(w, 1.0 / n);
            return w;
        }
        double norm = (1 - lambda) / (1 - Math.pow(lambda, n));
        for (int i = 0; i < n; i++) {
            w[i] = Math.pow(lambda, n - 1 - i) * norm;
        }
        return w;
    }

    /**
     * Rescales each historical profit and loss from the volatility of its day to the volatility of today: {@code pnl[i] * sigmaNow / sigma[i]}
     * (the filtered historical simulation of Barone-Adesi and Giannopoulos). {@code sigma} is supplied by the caller (for example from
     * an EWMA variance or a GARCH fit) and must be positive.
     */
    public static double[] volatilityScaled(Vec pnl, Vec sigma, double sigmaNow) {
        if (sigma.length() != pnl.length()) {
            throw new MathException("one volatility per scenario is needed: " + sigma.length() + " against " + pnl.length());
        }
        if (!(sigmaNow > 0) || Double.isInfinite(sigmaNow)) {
            throw new MathException("the volatility of today must be positive and finite: " + sigmaNow);
        }
        double[] out = new double[pnl.length()];
        for (int i = 0; i < out.length; i++) {
            double s = sigma.get(i);
            if (!(s > 0) || Double.isInfinite(s)) {
                throw new MathException("the volatility of scenario " + i + " must be positive and finite: " + s);
            }
            out[i] = pnl.get(i) * sigmaNow / s;
        }
        return out;
    }
}
