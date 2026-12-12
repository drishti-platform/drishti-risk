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

/**
 * The measures of historical-simulation VaR read from a scope's P&amp;L vector (gains positive), VAR_GUIDE.md section 18. Every
 * function works on plain {@code double[]} and returns losses as positive numbers.
 *
 * <ul>
 *   <li><b>Rank rule</b> ({@link RankRule}): {@code KTH_WORST} takes the k-th worst value, k = ceil(N (1 - a)) (the 6th worst of 509 at
 *       99%); {@code INTERPOLATED} interpolates linearly between the order statistics around N (1 - a).</li>
 *   <li><b>ES(a)</b>: minus the mean of the k worst values, k = ceil(N (1 - a)) (the 13 worst of 509 at 97.5%).</li>
 *   <li><b>Component VaR</b>: a part's mean P&amp;L over the scope's scenarios ranked k - h .. k + h (h = window / 2), scaled so the
 *       parts add up to the VaR exactly (Euler allocation on a smoothed tail; without the scale they add up to the smoothed VaR).</li>
 *   <li><b>Component ES</b>: a part's mean P&amp;L over the scope's ES scenarios: adds up to ES exactly.</li>
 * </ul>
 * The order of scenarios breaks ties by index (the older scenario first), the same rule as tools/packgen/var/varmath.py, so the demo
 * data's stored figures and the engine's are the same numbers.
 */
public final class VarMath {

    private static final double EPS = 1e-9;

    /** How VaR is read from the sorted vector (open question 3 of the engine design, VAR_GUIDE.md section 23.2; {@code drishti.module.banking.var.rank-rule}). */
    public enum RankRule { KTH_WORST, INTERPOLATED, SMOOTHED }

    /** Smoothed tail rule: the number of tail days averaged, ranks max(1, k - 5) .. k (a constant, not a setting). */
    public static final int TAIL_WINDOW = 6;
    /** Smoothed tail rule: the decay lambda (each deeper day weighs lambda times the one before) and its bounds. */
    public static final double DECAY_DEFAULT = 0.5;
    public static final double DECAY_MIN = 0.20;
    public static final double DECAY_MAX = 0.80;

    /** The decay, or an IllegalArgumentException naming the bounds (never clamped); NaN is refused. */
    public static double checkDecay(double decay) {
        if (Double.isNaN(decay) || decay < DECAY_MIN || decay > DECAY_MAX) {
            throw new IllegalArgumentException("tailDecay " + decay + " is outside " + DECAY_MIN + " to " + DECAY_MAX);
        }
        return decay;
    }

    /**
     * The smoothed rule's weights, the VaR day (rank k) first: lambda^j / sum, over W = min(k, {@link #TAIL_WINDOW}) days. Fixed arithmetic
     * (lambda^j by repeated multiplication, summed j = 0..W-1, one division) so every implementation gives the same bits.
     */
    public static double[] tailWeights(int n, double alpha, double decay) {
        checkDecay(decay);
        if (n == 0) {
            return new double[0];
        }
        int w = Math.min(rank(n, alpha), TAIL_WINDOW);
        double[] pow = new double[w];
        double den = 0;
        double p = 1.0;
        for (int j = 0; j < w; j++) {
            pow[j] = p;
            den += p;
            p *= decay;
        }
        double[] out = new double[w];
        for (int j = 0; j < w; j++) {
            out[j] = pow[j] / den;
        }
        return out;
    }

    /** Smoothed VaR with the order known: sum lambda^j L(k-j) over sum lambda^j, L(r) the loss at rank r (rank 1 the worst). */
    public static double smoothedVar(double[] v, int[] order, double alpha, double decay) {
        checkDecay(decay);
        int n = v.length;
        if (n == 0) {
            return 0;
        }
        int k = rank(n, alpha);
        int w = Math.min(k, TAIL_WINDOW);
        double num = 0;
        double den = 0;
        double p = 1.0;
        for (int j = 0; j < w; j++) {
            num += p * -v[order[k - j - 1]];
            den += p;
            p *= decay;
        }
        return num / den;
    }

    /** A part's component under the smoothed rule: minus its weighted P&amp;L on the tail days, weights {@link #tailWeights}; the parts add up to the smoothed VaR (scale 1). */
    public static double smoothedComponent(double[] part, int[] order, double alpha, double decay) {
        checkDecay(decay);
        int n = order.length;
        if (n == 0) {
            return 0;
        }
        int k = rank(n, alpha);
        int w = Math.min(k, TAIL_WINDOW);
        double num = 0;
        double den = 0;
        double p = 1.0;
        for (int j = 0; j < w; j++) {
            num += p * -part[order[k - j - 1]];
            den += p;
            p *= decay;
        }
        return num / den;
    }

    private VarMath() {}

    /** k = ceil(N (1 - a)), at least 1. */
    public static int rank(int n, double alpha) {
        return Math.max(1, Math.min(n, (int) Math.ceil(n * (1.0 - alpha) - EPS)));
    }

    /**
     * Two scenario P&amp;Ls closer than this, relative to the vector's largest absolute value, are a <b>near tie</b> (HIGH_PERFORMANCE_NATIVE.md
     * section 6.2): the sums of the Java and the BLAS paths may differ in their last bits, and a near tie must not flip the VaR scenario.
     */
    public static final double NEAR_TIE = 1e-12;

    /**
     * Scenario indices from the worst value to the best. Ties and <b>near ties</b> (values within {@link #NEAR_TIE} of the vector's largest
     * absolute value of each other, chained) are ordered by scenario date, the older first, which is the lower index (the scenario set's
     * dates ascend), so the order, the VaR scenario and every component VaR are the same whichever path summed the vector. No boxing: a
     * merge sort over an int[], then one pass over the near-tie groups.
     */
    public static int[] order(double[] v) {
        int[] idx = exactOrder(v);
        double tol = tolerance(v);
        if (tol > 0) {
            for (int i = 0; i < idx.length;) {
                int j = i + 1;
                while (j < idx.length && v[idx[j]] - v[idx[j - 1]] <= tol) {
                    j++;
                }
                if (j - i > 1) {
                    java.util.Arrays.sort(idx, i, j);                // the group by scenario date (index)
                }
                i = j;
            }
        }
        return idx;
    }

    /** The near-tie distance of {@code v}: {@link #NEAR_TIE} times its largest absolute finite value (0 for a vector of zeros). */
    static double tolerance(double[] v) {
        double m = 0;
        for (double x : v) {
            if (Double.isFinite(x)) {
                m = Math.max(m, Math.abs(x));
            }
        }
        return NEAR_TIE * m;
    }

    /** Scenario indices from the worst value to the best, exact ties by index (the order before near ties). */
    static int[] exactOrder(double[] v) {
        int n = v.length;
        int[] idx = new int[n];
        for (int i = 0; i < n; i++) {
            idx[i] = i;
        }
        int[] tmp = new int[n];
        for (int width = 1; width < n; width *= 2) {
            for (int lo = 0; lo < n - width; lo += 2 * width) {
                int mid = lo + width;
                int hi = Math.min(lo + 2 * width, n);
                int i = lo;
                int j = mid;
                int k = lo;
                while (i < mid && j < hi) {
                    int a = idx[i];
                    int b = idx[j];
                    if (v[a] < v[b] || v[a] == v[b] && a < b) {
                        tmp[k++] = a;
                        i++;
                    } else {
                        tmp[k++] = b;
                        j++;
                    }
                }
                while (i < mid) {
                    tmp[k++] = idx[i++];
                }
                while (j < hi) {
                    tmp[k++] = idx[j++];
                }
                System.arraycopy(tmp, lo, idx, lo, hi - lo);
            }
        }
        return idx;
    }

    /** The most worst values a VaR takes by selection rather than a full {@link #order(double[])} (2.9.7). */
    static final int SELECT_MAX = 64;

    /**
     * VaR at {@code alpha} by the rank rule: the same value as {@code var(v, order(v), alpha, rule)}, to the bit. Only the worst
     * {@code k} (or {@code k + 1}) values are needed, so they are kept in a small buffer in the order's own terms (ascending, ties in
     * index order) instead of ordering every scenario (2.9.7: each part's standalone VaR and each incremental VaR asked one). A
     * vector holding NaN, or a rank above {@link #SELECT_MAX}, takes the full order.
     */
    public static double var(double[] v, double alpha, RankRule rule) {
        return var(v, alpha, rule, DECAY_DEFAULT);
    }

    /** {@link #var(double[], double, RankRule)} with the smoothed rule's decay (ignored by the other rules). */
    public static double var(double[] v, double alpha, RankRule rule, double decay) {
        int n = v.length;
        if (n == 0) {
            return 0;
        }
        if (rule == RankRule.SMOOTHED) {
            checkDecay(decay);
            int k = rank(n, alpha);
            int w = Math.min(k, TAIL_WINDOW);
            double[] worst = worst(v, k);
            if (worst != null) {
                for (int r = k - w; r < k; r++) {
                    if (nearTie(v, worst[r])) {
                        worst = null;                            // a near tie in the window: the order decides
                        break;
                    }
                }
            }
            if (worst == null) {
                return smoothedVar(v, order(v), alpha, decay);
            }
            double num = 0;
            double den = 0;
            double p = 1.0;
            for (int j = 0; j < w; j++) {
                num += p * -worst[k - j - 1];
                den += p;
                p *= decay;
            }
            return num / den;
        }
        int lo;
        int hi;
        double w = 0;
        if (rule == RankRule.INTERPOLATED) {
            double pos = n * (1.0 - alpha);
            lo = Math.max(1, (int) Math.floor(pos));
            hi = Math.min(n, lo + 1);
            w = Math.min(1.0, Math.max(0.0, pos - lo));
        } else {
            lo = rank(n, alpha);
            hi = lo;
        }
        double[] worst = worst(v, hi);
        if (worst != null && (nearTie(v, worst[lo - 1]) || nearTie(v, worst[hi - 1]))) {
            worst = null;                                        // the value at the rank has a near tie: the order decides which
        }
        if (worst == null) {
            return var(v, order(v), alpha, rule);
        }
        return rule == RankRule.INTERPOLATED ? -((1 - w) * worst[lo - 1] + w * worst[hi - 1]) : -worst[lo - 1];
    }

    /** True when another value of {@code v} lies within the near-tie distance of {@code x} (a value equal to {@code x} included). */
    static boolean nearTie(double[] v, double x) {
        double tol = tolerance(v);
        int close = 0;
        for (double y : v) {
            if (Math.abs(y - x) <= tol && ++close > 1) {
                return true;
            }
        }
        return false;
    }

    /**
     * The {@code m} smallest values of {@code v} in {@link #order(double[])}'s order (ascending; equal values in index order, so 0.0 and
     * -0.0 come as the order has them); null when {@code m} is above {@link #SELECT_MAX} or a value is NaN.
     */
    static double[] worst(double[] v, int m) {
        if (m > SELECT_MAX || m < 1) {
            return null;
        }
        double[] buf = new double[m];
        int c = 0;
        for (double x : v) {
            if (Double.isNaN(x)) {
                return null;
            }
            if (c == m && !(x < buf[m - 1])) {
                continue;                                            // not among the m worst (an equal value comes after: a later index)
            }
            int p = c < m ? c++ : m - 1;
            while (p > 0 && x < buf[p - 1]) {
                buf[p] = buf[p - 1];
                p--;
            }
            buf[p] = x;
        }
        return buf;
    }

    public static double var(double[] v, double alpha) {
        return var(v, alpha, RankRule.KTH_WORST);
    }

    /** VaR with the order already known. */
    public static double var(double[] v, int[] order, double alpha, RankRule rule) {
        return var(v, order, alpha, rule, DECAY_DEFAULT);
    }

    /** VaR with the order already known and the smoothed rule's decay (ignored by the other rules). */
    public static double var(double[] v, int[] order, double alpha, RankRule rule, double decay) {
        int n = v.length;
        if (n == 0) {
            return 0;
        }
        if (rule == RankRule.SMOOTHED) {
            return smoothedVar(v, order, alpha, decay);
        }
        if (rule == RankRule.INTERPOLATED) {
            double pos = n * (1.0 - alpha);                 // 1-based rank, between order statistics
            int lo = Math.max(1, (int) Math.floor(pos));
            int hi = Math.min(n, lo + 1);
            double w = Math.min(1.0, Math.max(0.0, pos - lo));
            return -((1 - w) * v[order[lo - 1]] + w * v[order[hi - 1]]);
        }
        return -v[order[rank(n, alpha) - 1]];
    }

    /** Expected shortfall at {@code alpha}: minus the mean of the ceil(N (1 - a)) worst values. */
    public static double es(double[] v, double alpha) {
        return es(v, order(v), alpha);
    }

    public static double es(double[] v, int[] order, double alpha) {
        int k = rank(v.length, alpha);
        double s = 0;
        for (int i = 0; i < k; i++) {
            s += v[order[i]];
        }
        return v.length == 0 ? 0 : -s / k;
    }

    /** The scenarios component VaR averages over: ranks k - h .. k + h of the scope's order. */
    public static int[] tail(int[] order, double alpha, int window) {
        int n = order.length;
        int k = rank(n, alpha);
        int h = Math.max(0, window / 2);
        int lo = Math.max(1, k - h);
        int hi = Math.min(n, k + h);
        int[] out = new int[hi - lo + 1];
        System.arraycopy(order, lo - 1, out, 0, out.length);
        return out;
    }

    /** The scope's VaR as the components see it: minus its mean over the tail scenarios. */
    public static double smoothedVar(double[] total, int[] tail) {
        double s = 0;
        for (int j : tail) {
            s += total[j];
        }
        return tail.length == 0 ? 0 : -s / tail.length;
    }

    /**
     * Each part's component VaR: minus its mean over the tail scenarios, times {@code scale} (VaR / smoothed VaR to make the parts add up
     * to the VaR, 1 to add up to the smoothed VaR).
     */
    public static double component(double[] part, int[] tail, double scale) {
        double s = 0;
        for (int j : tail) {
            s += part[j];
        }
        return tail.length == 0 ? 0 : -s / tail.length * scale;
    }

    /** A part's component under weights: minus the weighted sum of its P&amp;L over {@code tail} (the smoothed rule, scale 1). */
    public static double component(double[] part, int[] tail, double[] weights) {
        double s = 0;
        for (int i = 0; i < tail.length; i++) {
            s += weights[i] * part[tail[i]];
        }
        return -s;
    }

    /** The scale that makes components add up to the VaR exactly (1 when the smoothed VaR is about zero). */
    public static double componentScale(double var, double smoothed) {
        return Math.abs(smoothed) > EPS ? var / smoothed : 1.0;
    }

    /** A part's component ES: minus its mean over the scope's ES scenarios (the parts add up to ES exactly). */
    public static double componentEs(double[] part, int[] order, double alpha) {
        int k = rank(order.length, alpha);
        double s = 0;
        for (int i = 0; i < k; i++) {
            s += part[order[i]];
        }
        return order.length == 0 ? 0 : -s / k;
    }

    /** {@code a - b}, element by element, into a new array. */
    public static double[] minus(double[] a, double[] b) {
        double[] out = new double[a.length];
        for (int j = 0; j < a.length; j++) {
            out[j] = a[j] - b[j];
        }
        return out;
    }

    /** {@code acc += v}. */
    public static void addInto(double[] acc, double[] v) {
        for (int j = 0; j < acc.length; j++) {
            acc[j] += v[j];
        }
    }
}
