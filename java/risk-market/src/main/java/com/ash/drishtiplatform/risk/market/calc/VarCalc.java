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

import java.util.ArrayList;
import java.util.List;

/**
 * The figures a screen shows for one scope, computed from its vector and its parts' (VAR_GUIDE.md section 18): the headline measures,
 * each part's standalone, component, incremental and marginal VaR, a histogram with its VaR and ES marks, the worst scenarios. All
 * of it is small (a few hundred numbers) whatever the scope's size: the screens are sent summaries, never vectors per part.
 *
 * @param confidence VaR's (0.99)
 * @param esConfidence ES's (0.975)
 * @param rule the rank rule
 * @param window component VaR's smoothing window (5 scenarios around the VaR rank)
 * @param scaleToVar components scaled to add up to the VaR exactly (else to the smoothed VaR)
 * @param decay the smoothed rule's decay lambda ({@link VarMath#DECAY_MIN} to {@link VarMath#DECAY_MAX}); read only when the rule is SMOOTHED
 */
public record VarCalc(double confidence, double esConfidence, VarMath.RankRule rule, int window, boolean scaleToVar, double decay) {

    public VarCalc {
        if (rule == VarMath.RankRule.SMOOTHED) {
            VarMath.checkDecay(decay);
        }
    }

    /** The standard rules: the decay is the default and unused. */
    public VarCalc(double confidence, double esConfidence, VarMath.RankRule rule, int window, boolean scaleToVar) {
        this(confidence, esConfidence, rule, window, scaleToVar, VarMath.DECAY_DEFAULT);
    }

    /** This calculation with the smoothed tail rule at {@code decay} (a refused decay throws). */
    public VarCalc smoothed(double decay) {
        return new VarCalc(confidence, esConfidence, VarMath.RankRule.SMOOTHED, window, scaleToVar, decay);
    }

    public static VarCalc defaults() {
        return new VarCalc(0.99, 0.975, VarMath.RankRule.KTH_WORST, 5, true);
    }

    /**
     * A scope's measures.
     *
     * @param var VaR at the confidence
     * @param es ES at its confidence
     * @param order scenario indices worst first
     * @param tail the scenarios components average over
     * @param smoothed the VaR as the components see it
     * @param scale the components' scale
     * @param varScenario the scenario that sets the VaR (rank k)
     * @param k the VaR rank
     * @param esCount the scenarios ES averages
     * @param tailWeights under the smoothed rule: the weights of {@code tail} (the VaR day first, adding to 1); null under the standard rules
     */
    public record Measures(double var, double es, int[] order, int[] tail, double smoothed, double scale, int varScenario, int k, int esCount,
            double[] tailWeights) {

        public Measures(double var, double es, int[] order, int[] tail, double smoothed, double scale, int varScenario, int k, int esCount) {
            this(var, es, order, tail, smoothed, scale, varScenario, k, esCount, null);
        }

        /** A part's component VaR in this scope: the weighted tail under the smoothed rule (scale 1), else the mean over the tail times the scale. */
        public double component(double[] part) {
            return tailWeights != null ? VarMath.component(part, tail, tailWeights) : VarMath.component(part, tail, scale);
        }
    }

    /** One part of a scope (a child node, a position, a trade). */
    public record Part(String key, String label, String kind, double[] vector, double size) {}

    /**
     * A part's contribution.
     *
     * @param standaloneVar its own VaR
     * @param standaloneEs its own ES
     * @param componentVar its share of the scope's VaR (the parts add up to it)
     * @param componentEs its share of the scope's ES (the parts add up to it)
     * @param pct component VaR over the scope's VaR
     * @param incrementalVar the scope's VaR minus the scope's VaR without the part
     * @param marginalPer1m component VaR per million of the part's size (market value), NaN without a size
     */
    public record Contribution(String key, String label, String kind, double standaloneVar, double standaloneEs, double componentVar,
            double componentEs, double pct, double incrementalVar, double marginalPer1m) {}

    /** A histogram of the scenario P&amp;Ls: bin {@code i} counts values in {@code [edges[i], edges[i+1])} (the last bin closed). */
    public record Histogram(double[] edges, int[] counts) {}

    public Measures measures(double[] v) {
        int[] order = VarMath.order(v);
        if (rule == VarMath.RankRule.SMOOTHED) {
            double[] weights = VarMath.tailWeights(v.length, confidence, decay);
            int k = VarMath.rank(v.length, confidence);
            int[] tail = new int[weights.length];
            for (int j = 0; j < tail.length; j++) {
                tail[j] = order[k - j - 1];
            }
            double var = VarMath.smoothedVar(v, order, confidence, decay);
            return new Measures(var, VarMath.es(v, order, esConfidence), order, tail, var, 1.0, v.length == 0 ? -1 : order[k - 1], k,
                    VarMath.rank(v.length, esConfidence), weights);
        }
        double var = VarMath.var(v, order, confidence, rule);
        double es = VarMath.es(v, order, esConfidence);
        int[] tail = VarMath.tail(order, confidence, window);
        double smoothed = VarMath.smoothedVar(v, tail);
        double scale = scaleToVar ? VarMath.componentScale(var, smoothed) : 1.0;
        int k = VarMath.rank(v.length, confidence);
        return new Measures(var, es, order, tail, smoothed, scale, v.length == 0 ? -1 : order[k - 1], k, VarMath.rank(v.length, esConfidence));
    }

    /** The VaR of {@code v} alone: {@code measures(v).var()} to the bit, without ordering every scenario (2.9.7). */
    public double var(double[] v) {
        return VarMath.var(v, confidence, rule, decay);
    }

    /** Each part's figures in the scope whose vector is {@code total}. Parts that do not add up to the total are fine (a selection). */
    public List<Contribution> contributions(double[] total, Measures m, List<Part> parts) {
        return contributions(total, m, parts, i -> null);
    }

    /**
     * The same, each part's own measures taken from {@code known} when it has them (a node's or a position's, measured once and kept by
     * the caller: {@code measures} of the same vector, so the same bits); null: measured here.
     */
    public List<Contribution> contributions(double[] total, Measures m, List<Part> parts, java.util.function.IntFunction<Measures> known) {
        List<Contribution> out = new ArrayList<>(parts.size());
        for (int i = 0; i < parts.size(); i++) {
            Part p = parts.get(i);
            Measures kept = known.apply(i);
            Measures own = kept != null ? kept : measures(p.vector());
            double comp = m.component(p.vector());
            double compEs = VarMath.componentEs(p.vector(), m.order(), esConfidence);
            double without = VarMath.var(VarMath.minus(total, p.vector()), confidence, rule, decay);
            double marginal = Double.isNaN(p.size()) || p.size() == 0 ? Double.NaN : comp / Math.abs(p.size()) * 1_000_000;
            out.add(new Contribution(p.key(), p.label(), p.kind(), own.var(), own.es(), comp, compEs, m.var() == 0 ? 0 : comp / m.var(),
                    m.var() - without, marginal));
        }
        return out;
    }

    /** A histogram of {@code v} in {@code bins} equal bins between its smallest and largest value. */
    public static Histogram histogram(double[] v, int bins) {
        double lo = Double.POSITIVE_INFINITY;
        double hi = Double.NEGATIVE_INFINITY;
        for (double x : v) {
            if (!Double.isNaN(x)) {
                lo = Math.min(lo, x);
                hi = Math.max(hi, x);
            }
        }
        if (lo > hi) {
            return new Histogram(new double[] {0, 0}, new int[1]);
        }
        if (hi == lo) {
            hi = lo + 1;
        }
        double[] edges = new double[bins + 1];
        for (int i = 0; i <= bins; i++) {
            edges[i] = lo + (hi - lo) * i / bins;
        }
        int[] counts = new int[bins];
        for (double x : v) {
            if (!Double.isNaN(x)) {
                counts[Math.min(bins - 1, (int) ((x - lo) / (hi - lo) * bins))]++;
            }
        }
        return new Histogram(edges, counts);
    }
}
