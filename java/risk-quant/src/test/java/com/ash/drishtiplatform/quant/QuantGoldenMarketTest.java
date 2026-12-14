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
package com.ash.drishtiplatform.quant;

import com.ash.drishtiplatform.quant.var.Backtest;
import com.ash.drishtiplatform.quant.var.ParametricVar;
import com.ash.drishtiplatform.quant.var.StressWindows;
import com.ash.drishtiplatform.quant.var.VarCalc;
import com.ash.drishtiplatform.quant.var.VarLens;
import com.ash.drishtiplatform.quant.var.VarMath;
import com.ash.drishtiplatform.quant.var.VarWhatIfMath;
import static com.ash.drishtiplatform.quant.GoldenSupport.c;
import static org.assertj.core.api.Assertions.assertThat;

import com.ash.drishtiplatform.math.spi.DrishtiMath;
import com.ash.drishtiplatform.quant.method.MethodChoices;
import com.ash.drishtiplatform.quant.frtb.Drc;
import com.ash.drishtiplatform.quant.frtb.FactorDictionary;
import com.ash.drishtiplatform.quant.frtb.FrtbChoices;
import com.ash.drishtiplatform.quant.frtb.FrtbCompare;
import com.ash.drishtiplatform.quant.frtb.FrtbExamples;
import com.ash.drishtiplatform.quant.frtb.FrtbInput;
import com.ash.drishtiplatform.quant.frtb.FrtbParams;
import com.ash.drishtiplatform.quant.frtb.FrtbSa;
import com.ash.drishtiplatform.quant.frtb.Rrao;
import com.ash.drishtiplatform.quant.frtb.Sbm;
import com.ash.drishtiplatform.quant.frtb.SbmCorrelations;
import com.ash.drishtiplatform.quant.frtb.SbmModel;
import com.ash.drishtiplatform.quant.GoldenSupport.Case;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.SplittableRandom;
import java.util.function.Supplier;
import org.junit.jupiter.api.Test;

/**
 * The golden vectors of the market half of Drishti Quant (M5, R0), recorded on the code BEFORE it moved into {@code risk-quant}: the measures
 * and rules (VarMath, VarCalc, VarLens, StressWindows, VarWhatIfMath, Backtest, ParametricVar), FRTB-SA (parameters, SBM, DRC, RRAO, the
 * comparison) and the method choices. After the move the same cases must give the same bits ({@code -Dquant.golden.record=true} records,
 * anything else replays). Every public method of those classes is named by at least one case: a gap fails the test.
 */
class QuantGoldenMarketTest {

    static final String FILE = "quant-market.txt.gz";

    // ---- inputs: SplittableRandom(20261214) only ----------------------------------------------------------------------------------

    /** n Gaussian scenario P&amp;Ls (x 1e6); every 17th repeats its predecessor (a tie), every 29th is the predecessor x (1 + 1e-13) (a near tie). */
    static double[] pnl(int n) {
        return pnl(n, 1.0);
    }

    static double[] pnl(int n, double scale) {
        SplittableRandom r = new SplittableRandom(20261214L);
        double[] v = new double[n];
        for (int i = 0; i < n; i++) {
            double u1 = 1 - r.nextDouble();
            double u2 = r.nextDouble();
            v[i] = Math.sqrt(-2 * Math.log(u1)) * Math.cos(2 * Math.PI * u2) * 1e6 * scale;
        }
        for (int i = 1; i < n; i++) {
            if (i % 17 == 0) {
                v[i] = v[i - 1];
            } else if (i % 29 == 0) {
                v[i] = v[i - 1] * (1 + 1e-13);
            }
        }
        return v;
    }

    static double[] other(int n, long salt) {
        SplittableRandom r = new SplittableRandom(20261214L + salt);
        double[] v = new double[n];
        for (int i = 0; i < n; i++) {
            v[i] = (r.nextDouble() - 0.5) * 2e6;
        }
        return v;
    }

    static final int[] SIZES = {1, 7, 250, 500, 509, 1000};
    static final double[] CONF = {0.95, 0.975, 0.99};
    static final double[] DECAYS = {0.2, 0.35, 0.5, 0.8};

    static List<Case> cases() {
        List<Case> cs = new ArrayList<>();
        varMath(cs);
        varCalc(cs);
        varLens(cs);
        stress(cs);
        whatIf(cs);
        backtest(cs);
        parametric(cs);
        frtb(cs);
        return cs;
    }

    static void add(List<Case> cs, String id, String methods, Supplier<Object> out) {
        cs.add(c(id, methods, out));
    }

    // ---- VarMath -------------------------------------------------------------------------------------------------------------------

    static void varMath(List<Case> cs) {
        for (int n : SIZES) {
            double[] v = pnl(n);
            for (double a : CONF) {
                String k = "n" + n + "-a" + a;
                add(cs, "varmath-rank-" + k, "VarMath.rank", () -> VarMath.rank(n, a));
                for (VarMath.RankRule rule : VarMath.RankRule.values()) {
                    if (rule == VarMath.RankRule.SMOOTHED) {
                        for (double d : DECAYS) {
                            add(cs, "varmath-var-" + k + "-smoothed-" + d, "VarMath.var VarMath.tailWeights VarMath.checkDecay",
                                    () -> new Object[] {VarMath.var(v, a, rule, d), VarMath.tailWeights(n, a, d), VarMath.checkDecay(d)});
                            add(cs, "varmath-smoothedvar-" + k + "-" + d, "VarMath.smoothedVar VarMath.order VarMath.smoothedComponent",
                                    () -> {
                                        int[] o = VarMath.order(v);
                                        return new Object[] {VarMath.smoothedVar(v, o, a, d), VarMath.smoothedComponent(other(n, 1), o, a, d)};
                                    });
                        }
                    } else {
                        add(cs, "varmath-var-" + k + "-" + rule, "VarMath.var VarMath.order",
                                () -> new Object[] {VarMath.var(v, a, rule), VarMath.var(v, VarMath.order(v), a, rule)});
                    }
                }
                add(cs, "varmath-var2-" + k, "VarMath.var", () -> VarMath.var(v, a));
                add(cs, "varmath-var-decay-" + k, "VarMath.var",
                        () -> VarMath.var(v, VarMath.order(v), a, VarMath.RankRule.SMOOTHED, 0.35));
                add(cs, "varmath-es-" + k, "VarMath.es VarMath.order", () -> new Object[] {VarMath.es(v, a), VarMath.es(v, VarMath.order(v), a)});
                add(cs, "varmath-tail-" + k, "VarMath.tail VarMath.smoothedVar VarMath.component VarMath.componentScale VarMath.componentEs VarMath.minus",
                        () -> {
                            int[] o = VarMath.order(v);
                            int[] t = VarMath.tail(o, a, 5);
                            double[] part = other(n, 2);
                            double var = VarMath.var(v, o, a, VarMath.RankRule.KTH_WORST);
                            double sm = VarMath.smoothedVar(v, t);
                            double[] w = new double[t.length];
                            java.util.Arrays.fill(w, 1.0 / Math.max(1, t.length));
                            return new Object[] {t, sm, VarMath.component(part, t, VarMath.componentScale(var, sm)), VarMath.component(part, t, w),
                                VarMath.componentEs(part, o, a), VarMath.minus(v, part)};
                        });
            }
            add(cs, "varmath-order-" + n, "VarMath.order", () -> VarMath.order(v));
            add(cs, "varmath-addinto-" + n, "VarMath.addInto", () -> {
                double[] acc = new double[n];
                VarMath.addInto(acc, v);
                VarMath.addInto(acc, other(n, 3));
                return acc;
            });
        }
    }

    // ---- VarCalc -------------------------------------------------------------------------------------------------------------------

    static void varCalc(List<Case> cs) {
        for (int n : SIZES) {
            double[] v = pnl(n);
            for (VarCalc calc : List.of(VarCalc.defaults(), VarCalc.defaults().smoothed(0.35))) {
                String k = "n" + n + "-" + calc.rule();
                add(cs, "varcalc-measures-" + k, "VarCalc.measures VarCalc.var VarCalc.defaults VarCalc.smoothed VarCalc.Measures.component",
                        () -> {
                            VarCalc.Measures m = calc.measures(v);
                            return new Object[] {calc, m, calc.var(v), m.component(other(n, 4))};
                        });
                if (n >= 250) {
                    add(cs, "varcalc-contributions-" + k, "VarCalc.contributions", () -> {
                        double[] total = new double[n];
                        List<VarCalc.Part> parts = new ArrayList<>();
                        for (int p = 0; p < 5; p++) {
                            double[] x = other(n, 10 + p);
                            VarMath.addInto(total, x);
                            parts.add(new VarCalc.Part("P" + p, "part " + p, "POSITION", x, p == 3 ? Double.NaN : 1_000_000.0 * (p + 1)));
                        }
                        VarCalc.Measures m = calc.measures(total);
                        return new Object[] {calc.contributions(total, m, parts),
                            calc.contributions(total, m, parts, i -> i % 2 == 0 ? calc.measures(parts.get(i).vector()) : null)};
                    });
                }
            }
            add(cs, "varcalc-histogram-" + n, "VarCalc.histogram", () -> VarCalc.histogram(v, 20));
        }
    }

    // ---- VarLens -------------------------------------------------------------------------------------------------------------------

    static void varLens(List<Case> cs) {
        double[] v = pnl(509);
        for (VarLens.Method m : VarLens.Method.values()) {
            for (int days : new int[] {1, 10}) {
                for (boolean stressed : new boolean[] {false, true}) {
                    String k = m + "-" + days + "-" + stressed;
                    add(cs, "varlens-all-" + k, "VarLens.Method.word VarLens.withStressed VarLens.withTailDecay VarLens.smoothed VarLens.set VarLens.tenDay "
                            + "VarLens.horizon VarLens.methodName VarLens.label VarLens.key VarLens.calc VarLens.width VarLens.apply VarLens.measures "
                            + "VarLens.describe VarLens.dates VarLens.windowStart", () -> {
                        VarLens l = new VarLens(days, m, 0.99, 0.975, stressed, Double.NaN);
                        VarLens sm = l.withTailDecay(0.35);
                        List<java.time.LocalDate> dates = new ArrayList<>();
                        for (int i = 0; i < 509; i++) {
                            dates.add(java.time.LocalDate.of(2024, 1, 1).plusDays(i));
                        }
                        double[] lensed = l.apply(v);
                        return new Object[] {l, l.withStressed(!stressed), sm, sm.smoothed(), l.smoothed(), l.set(), l.tenDay(), l.horizon(),
                            l.methodName(), l.label(), l.key(), l.calc(VarCalc.defaults()), sm.calc(VarCalc.defaults()), l.width(509), lensed,
                            l.measures(VarCalc.defaults(), v, lensed), sm.measures(VarCalc.defaults(), v, sm.apply(v)), l.describe(509),
                            l.dates(dates), l.windowStart(dates, 3), VarLens.Method.valueOf(m.name()).word()};
                    });
                }
            }
        }
        add(cs, "varlens-static", "VarLens.oneDay VarLens.parseHorizon VarLens.scaled VarLens.tenDaySum VarLens.pct VarLens.Method.parse", () -> new Object[] {
            VarLens.oneDay(0.99, 0.975), VarLens.parseHorizon("1d"), VarLens.parseHorizon("10d"), VarLens.scaled(v, 2.5), VarLens.tenDaySum(v),
            VarLens.pct(0.99), VarLens.pct(0.975), VarLens.Method.parse("sqrt10"), VarLens.Method.parse("sum"), new VarLens(10, null, 0.95, 0.95)});
    }

    // ---- StressWindows -------------------------------------------------------------------------------------------------------------

    static void stress(List<Case> cs) {
        double[] v = pnl(509);
        for (VarMath.RankRule rule : new VarMath.RankRule[] {VarMath.RankRule.KTH_WORST, VarMath.RankRule.INTERPOLATED}) {
            add(cs, "stress-rolling-" + rule, "StressWindows.rolling StressWindows.candidates StressWindows.worstDay StressWindows.tail", () -> {
                double[] r = StressWindows.rolling(v, 250, 0.99, rule);
                return new Object[] {r, StressWindows.candidates(r, 250, 3), StressWindows.worstDay(v, 0, 250), StressWindows.tail(v, 250, 0.99, rule)};
            });
        }
        add(cs, "stress-indexof", "StressWindows.indexOf", () -> new Object[] {StressWindows.indexOf(new String[] {"2024-01-01", "2024-01-02"}, "2024-01-02"),
            StressWindows.indexOf(new String[] {"2024-01-01"}, "2025-01-01")});
    }

    // ---- VarWhatIfMath -------------------------------------------------------------------------------------------------------------

    static void whatIf(List<Case> cs) {
        double[] before = pnl(509);
        for (int window : new int[] {0, 250}) {
            add(cs, "whatif-" + window, "VarWhatIfMath.of VarWhatIfMath.Result.changeVar VarWhatIfMath.Result.changeEs", () -> {
                List<VarWhatIfMath.Item> items = List.of(new VarWhatIfMath.Item("a", 1.0, other(509, 20)), new VarWhatIfMath.Item("b", -0.5, other(509, 21)),
                        new VarWhatIfMath.Item("c", 2.0, other(509, 22)));
                VarWhatIfMath.Result r = VarWhatIfMath.of(before, items, VarCalc.defaults(), window);
                return new Object[] {r, r.changeVar(), r.changeEs()};
            });
        }
    }

    // ---- Backtest ------------------------------------------------------------------------------------------------------------------

    static void backtest(List<Case> cs) {
        double[] p = pnl(250);
        double[] var = new double[250];
        java.util.Arrays.fill(var, 1.6e6);
        add(cs, "backtest-of", "Backtest.of", () -> new Object[] {Backtest.of(p, var, 0.99), Backtest.of(p, var, 0.975)});
        add(cs, "backtest-light", "Backtest.light", () -> {
            List<String> out = new ArrayList<>();
            for (int x = 0; x <= 12; x++) {
                out.add(Backtest.light(x, 250));
                out.add(Backtest.light(x, 100));
            }
            out.add(Backtest.light(3, 0));
            return out;
        });
        add(cs, "backtest-rows", "Backtest.rows", () -> {
            double[][] days = new double[250][];
            for (int i = 0; i < 250; i++) {
                days[i] = pnl(250, 1.0 + i / 100.0);
            }
            return new Object[] {Backtest.rows(pnl(250, 1.1), days, 0.99, 0.35), Backtest.rows(pnl(250), days, 0.975, 0.5)};
        });
    }

    // ---- ParametricVar -------------------------------------------------------------------------------------------------------------

    static void parametric(List<Case> cs) {
        for (boolean strict : new boolean[] {false, true}) {
            for (ParametricVar.Settings s : List.of(new ParametricVar.Settings(ParametricVar.Weighting.EQUAL, 0.94, strict),
                    new ParametricVar.Settings(ParametricVar.Weighting.EWMA, 0.94, strict), new ParametricVar.Settings(ParametricVar.Weighting.EWMA, 0.97, strict))) {
                String k = s.weighting() + "-" + s.lambda() + "-" + strict;
                for (int n : new int[] {7, 250, 509}) {
                    String id = (strict ? "risk-only-" : "") + "param-" + k + "-n" + n;
                    double[] v = pnl(n);
                    add(cs, id, "ParametricVar.weights ParametricVar.fit ParametricVar.of ParametricVar.Figures.expectedBeyond ParametricVar.component ParametricVar.curve "
                            + "ParametricVar.esFactor", () -> {
                        ParametricVar.Figures f = ParametricVar.of(v, 0.99, 0.975, s);
                        double[] part = other(n, 30);
                        double[] edges = new double[11];
                        for (int i = 0; i <= 10; i++) {
                            edges[i] = -4e6 + 0.8e6 * i;
                        }
                        return new Object[] {ParametricVar.weights(n, s), ParametricVar.fit(v, s), f, f.expectedBeyond(), ParametricVar.component(part, v, f),
                            ParametricVar.curve(f, edges, 21), ParametricVar.esFactor(0.975), ParametricVar.of(v, 0.95, 0.95, s)};
                    });
                }
                add(cs, (strict ? "risk-only-" : "") + "param-matrix-" + k, "ParametricVar.matrix", () -> {
                    List<double[]> parts = new ArrayList<>();
                    for (int i = 0; i < 4; i++) {
                        parts.add(other(250, 40 + i));
                    }
                    return ParametricVar.matrix(parts, s, DrishtiMath.javaArrayBlas());
                });
            }
        }
        add(cs, "param-weighting", "ParametricVar.Weighting.of ParametricVar.Weighting.text", () -> new Object[] {ParametricVar.Weighting.of("equal"),
            ParametricVar.Weighting.of("ewma"), ParametricVar.Weighting.of(null), ParametricVar.Weighting.EWMA.text(), ParametricVar.Weighting.EQUAL.text()});
        add(cs, "param-normal", "ParametricVar.phi ParametricVar.cdf ParametricVar.inverse", () -> {
            List<Double> out = new ArrayList<>();
            for (int i = 0; i <= 40; i++) {
                double x = -5 + 0.25 * i;
                out.add(ParametricVar.phi(x));
                out.add(ParametricVar.cdf(x));
                double p = i == 0 ? 1e-6 : i == 40 ? 1 - 1e-6 : i / 40.0;
                out.add(ParametricVar.inverse(p));
            }
            return out;
        });
        add(cs, "risk-only-param-normal-strict", "ParametricVar.phi ParametricVar.cdf ParametricVar.inverse", () -> {
            List<Double> out = new ArrayList<>();
            for (int i = 0; i <= 40; i++) {
                double x = -5 + 0.25 * i;
                out.add(ParametricVar.phi(x, true));
                out.add(ParametricVar.cdf(x, true));
                double p = i == 0 ? 1e-6 : i == 40 ? 1 - 1e-6 : i / 40.0;
                out.add(ParametricVar.inverse(p, true));
            }
            return out;
        });
        add(cs, "param-settings", "ParametricVar.Settings", () -> new Object[] {ParametricVar.Settings.EQUAL, new ParametricVar.Settings(ParametricVar.Weighting.EWMA, 0.9)});
    }

    // ---- FRTB-SA -------------------------------------------------------------------------------------------------------------------

    static FrtbInput randomInput() {
        SplittableRandom r = new SplittableRandom(20261214L);
        FactorDictionary d = FrtbExamples.dictionary();
        List<FrtbInput.Position> ps = new ArrayList<>();
        List<FrtbInput.Element> els = new ArrayList<>();
        List<String> names = new ArrayList<>();
        d.factors().forEach(f -> names.add(f.name()));
        java.util.Collections.sort(names);
        for (int i = 0; i < 8; i++) {
            ps.add(new FrtbInput.Position("RND-" + i, "EXAMPLE", Map.of("DESK", i % 2 == 0 ? "DESK-A" : "DESK-B")));
            for (String f : names) {
                if (r.nextInt(3) == 0) {
                    FactorDictionary.Factor fa = d.resolve(f);
                    String m = fa.riskClass().equals("EQ") ? "DELTA" : fa.type().equals("INFLATION") ? "IE01" : "DV01";
                    els.add(new FrtbInput.Element(i, fa, m, (r.nextDouble() - 0.5) * 2e4, Double.NaN, Double.NaN));
                }
            }
        }
        return new FrtbInput(ps, els, "USD", FrtbExamples.case4(), FrtbExamples.case5());
    }

    static Map<String, FrtbInput> inputs(FrtbParams p) {
        Map<String, FrtbInput> m = new java.util.LinkedHashMap<>();
        m.put("case1", FrtbExamples.case1());
        m.put("case2", FrtbExamples.case2());
        m.put("case3", FrtbExamples.case3());
        m.put("case4", new FrtbInput(List.of(), List.of(), "USD", FrtbExamples.case4(), null));
        m.put("case5", new FrtbInput(List.of(), List.of(), "USD", null, FrtbExamples.case5()));
        m.put("together", FrtbExamples.together());
        m.put("case7", FrtbExamples.case7(p));
        m.put("case9", FrtbExamples.case9());
        m.put("case10", FrtbExamples.case10());
        m.put("case3and10", FrtbExamples.case3and10());
        m.put("random", randomInput());
        return m;
    }

    static List<FrtbChoices> choices() {
        List<FrtbChoices> out = new ArrayList<>();
        out.add(FrtbChoices.defaults());
        out.addAll(FrtbChoices.defaults().alternatives());
        return out;
    }

    static void frtb(List<Case> cs) {
        FrtbParams p = FrtbParams.builtIn(com.ash.drishtiplatform.api.engine.text.StrictYaml::readMap);
        add(cs, "risk-only-frtb-params-builtin", "FrtbParams.builtIn FrtbParams.describe FrtbParams.girrTenorIndex FrtbParams.csrTenorIndex FrtbParams.csrSector "
                + "FrtbParams.Scenarios.apply", () -> new Object[] {p, p.describe(), p.girrTenorIndex(0.5), p.girrTenorIndex(7), p.csrTenorIndex(2), p.csrSector(3),
                    p.scenarios.apply(0, 0.5), p.scenarios.apply(1, 0.5), p.scenarios.apply(2, 0.5)});
        add(cs, "frtb-params-parse", "FrtbParams.parse FrtbParams.withOverrides FrtbParams.read", () -> {
            byte[] sbm = FrtbParams.builtIn(FrtbParams.SBM_RESOURCE);
            byte[] drc = FrtbParams.builtIn(FrtbParams.DRC_RESOURCE);
            java.nio.file.Path dir;
            try {
                dir = java.nio.file.Files.createDirectories(java.nio.file.Path.of("target", "golden-tmp", "frtb-params-parse"));
                java.nio.file.Files.write(dir.resolve("sbm.yaml"), sbm);
                java.nio.file.Files.write(dir.resolve("drc.yaml"), drc);
            } catch (java.io.IOException e) {
                throw new java.io.UncheckedIOException(e);
            }
            Map<String, String> ov = new java.util.TreeMap<>(Map.of("GIRR.delta.inflation-risk-weight", "0.0200", "drc.maturity.floor-years", "0.5"));
            return new Object[] {FrtbParams.parse(sbm, drc, Map.of(), com.ash.drishtiplatform.api.engine.text.StrictYaml::readMap), FrtbParams.parse(sbm, drc, ov, com.ash.drishtiplatform.api.engine.text.StrictYaml::readMap), FrtbParams.withOverrides(sbm, drc, ov, com.ash.drishtiplatform.api.engine.text.StrictYaml::readMap),
                FrtbParams.read(dir.resolve("sbm.yaml"), dir.resolve("drc.yaml"), ov, com.ash.drishtiplatform.api.engine.text.StrictYaml::readMap)};
        });
        for (Map.Entry<String, FrtbInput> en : inputs(p).entrySet()) {
            for (FrtbChoices ch : choices()) {
                String id = "frtb-" + en.getKey() + "-" + ch.key();
                add(cs, id, "FrtbSa.run FrtbSa.Result.total FrtbSa.Result.complete FrtbSa.Result.contributions FrtbSa.Result.contributionsBy Sbm.Result.sbm "
                        + "Sbm.Result.charge Sbm.Result.classTotal Sbm.Result.classes Sbm.Result.classCharge Sbm.Result.contributions "
                        + "Drc.Result.contributionsByLine", () -> {
                    FrtbSa.Result r = FrtbSa.run(en.getValue(), FrtbParams.builtIn(com.ash.drishtiplatform.api.engine.text.StrictYaml::readMap), ch);
                    List<Object> out = new ArrayList<>();
                    out.add(r);
                    out.add(r.total());
                    out.add(r.complete());
                    out.add(r.contributions());
                    out.add(r.contributionsBy("DESK"));
                    out.add(r.sbm().sbm());
                    for (String cls : r.sbm().classes()) {
                        for (int s = 0; s < 3; s++) {
                            out.add(r.sbm().classTotal(cls, s));
                            for (String ms : new String[] {"DELTA", "VEGA", "CURVATURE"}) {
                                out.add(r.sbm().charge(cls, ms, s));
                            }
                        }
                        for (String ms : new String[] {"DELTA", "VEGA", "CURVATURE"}) {
                            out.add(r.sbm().classCharge(cls, ms));
                        }
                    }
                    out.add(r.sbm().contributions(en.getValue().positions().size()));
                    out.add(r.drc().contributionsByLine());
                    return out;
                });
            }
        }
        add(cs, "frtb-examples", "FrtbExamples.case1 FrtbExamples.case2 FrtbExamples.case3 FrtbExamples.case4 FrtbExamples.case5 FrtbExamples.case7 "
                + "FrtbExamples.case9 FrtbExamples.case10 FrtbExamples.case3and10 FrtbExamples.together", () -> new Object[] {inputs(FrtbParams.builtIn(com.ash.drishtiplatform.api.engine.text.StrictYaml::readMap))});
        add(cs, "sbm-compute", "Sbm.compute", () -> Sbm.compute(new SbmModel(FrtbExamples.together(), FrtbParams.builtIn(com.ash.drishtiplatform.api.engine.text.StrictYaml::readMap), FrtbChoices.defaults())));
        add(cs, "frtb-compare", "FrtbCompare.compare", () -> {
            FrtbInput in = FrtbExamples.together();
            FrtbSa.Result base = FrtbSa.run(in, FrtbParams.builtIn(com.ash.drishtiplatform.api.engine.text.StrictYaml::readMap), FrtbChoices.defaults());
            List<Object> out = new ArrayList<>();
            for (FrtbChoices alt : FrtbChoices.defaults().alternatives()) {
                out.add(FrtbCompare.compare(base, FrtbSa.run(in, FrtbParams.builtIn(com.ash.drishtiplatform.api.engine.text.StrictYaml::readMap), alt), alt.key()));
            }
            return out;
        });
        add(cs, "frtb-missing", "Drc.missing Rrao.missing Drc.compute Rrao.compute", () -> new Object[] {Drc.missing(), Rrao.missing(),
            Drc.compute(FrtbExamples.case4(), FrtbParams.builtIn(com.ash.drishtiplatform.api.engine.text.StrictYaml::readMap)), Rrao.compute(FrtbExamples.case5(), FrtbParams.builtIn(com.ash.drishtiplatform.api.engine.text.StrictYaml::readMap))});
        add(cs, "frtb-dictionary", "FactorDictionary.resolve FactorDictionary.factors FactorDictionary.size FactorDictionary.version "
                + "FactorDictionary.search FactorDictionary.years FactorDictionary.Factor.whole FrtbExamples.dictionary", () -> {
            FactorDictionary d = FrtbExamples.dictionary();
            List<Object> out = new ArrayList<>();
            out.add(d.size());
            out.add(d.version());
            out.add(d.search("USD", 5));
            out.add(d.search("sofr", 2));
            for (FactorDictionary.Factor f : d.factors()) {
                out.add(d.resolve(f.name()));
                out.add(f.whole());
            }
            for (String t : new String[] {"3M", "6M", "1Y", "5Y", "10Y", "30Y"}) {
                out.add(FactorDictionary.years(t));
            }
            return out;
        });
        add(cs, "frtb-correlations", "SbmCorrelations.girrTenor SbmCorrelations.girrExact SbmCorrelations.maturity SbmCorrelations.rho "
                + "SbmCorrelations.curvatureRho SbmCorrelations.gamma SbmCorrelations.otherSector SbmModel.Risk.ws", () -> {
            List<Object> out = new ArrayList<>();
            FrtbParams pp = FrtbParams.builtIn(com.ash.drishtiplatform.api.engine.text.StrictYaml::readMap);
            for (FrtbChoices ch : List.of(FrtbChoices.defaults(), FrtbChoices.defaults().with("girr-correlation", "exact"))) {
                SbmCorrelations sc = new SbmCorrelations(pp, ch);
                for (double tk : new double[] {0.25, 1, 5, 10}) {
                    for (double tl : new double[] {0.5, 2, 10, 30}) {
                        out.add(sc.girrTenor(tk, tl));
                        out.add(sc.girrExact(tk, tl));
                        out.add(SbmCorrelations.maturity(0.03, tk, tl));
                    }
                }
                FrtbSa.Result r = FrtbSa.run(FrtbExamples.together(), pp, ch);
                List<SbmModel.Risk> rs = r.sbm().model.risks;
                for (SbmModel.Risk a : rs) {
                    out.add(a.ws());
                    for (SbmModel.Risk b : rs) {
                        out.add(sc.rho(a, b));
                    }
                }
                List<SbmModel.Curv> cv = r.sbm().model.curvs;
                for (SbmModel.Curv a : cv) {
                    for (SbmModel.Curv b : cv) {
                        out.add(sc.curvatureRho(a, b));
                    }
                }
                for (String cls : new String[] {"GIRR", "CSR_NONSEC", "EQ", "COM", "FX"}) {
                    for (String b : new String[] {"1", "2", "5", "12", "USD", "EUR"}) {
                        out.add(sc.otherSector(cls, b));
                        for (String b2 : new String[] {"1", "5", "USD", "EUR"}) {
                            out.add(attempt(() -> sc.gamma(cls, b, b2)));
                        }
                    }
                }
            }
            return out;
        });
        add(cs, "frtb-choices", "FrtbChoices.defaults FrtbChoices.get FrtbChoices.with FrtbChoices.of FrtbChoices.switches MethodChoices.get MethodChoices.with "
                + "MethodChoices.switches MethodChoices.overrides MethodChoices.asMap "
                + "MethodChoices.changed MethodChoices.regulatory MethodChoices.alternatives MethodChoices.key MethodChoices.pick", () -> {
            List<Object> out = new ArrayList<>();
            FrtbChoices d = FrtbChoices.defaults();
            out.add(d.switches());
            out.add(d.overrides());
            for (MethodChoices.Switch s : d.switches()) {
                out.add(d.get(s.name()));
            }
            out.add(d.regulatory());
            out.add(d.asMap());
            out.add(d.changed());
            out.add(d.key());
            FrtbChoices e = d.with("girr-correlation", "exact").with("scenario", "high");
            out.add(e.changed());
            out.add(e.regulatory());
            out.add(e.key());
            out.add(FrtbChoices.of(Map.of("scenario", "low"), Map.of("girr.delta.inflation-rw", "0.03")).key());
            out.add(FrtbChoices.of(Map.of("scenario", "low"), Map.of("girr.delta.inflation-rw", "0.03")).regulatory());
            out.add(e.alternatives());
            out.add(attempt(() -> d.with("scenario", "bogus")));
            out.add(attempt(() -> d.with("nope", "x")));
            out.add(attempt(() -> d.get("nope")));
            out.add(attempt(() -> MethodChoices.pick(d.switches(), "scenario", "LOW")));
            out.add(attempt(() -> FrtbChoices.of(Map.of("nope", "x"), null)));
            return out;
        });
    }

    static Object attempt(Supplier<Object> s) {
        try {
            return s.get();
        } catch (RuntimeException e) {
            return "!" + GoldenSupport.className(e) + ": " + GoldenSupport.message(e);
        }
    }

    // ---- the test ------------------------------------------------------------------------------------------------------------------

    static final List<Class<?>> CLASSES = List.of(VarMath.class, VarCalc.class, VarLens.class, StressWindows.class, VarWhatIfMath.class, Backtest.class,
            ParametricVar.class, FrtbSa.class, Sbm.class, SbmModel.class, SbmCorrelations.class, Drc.class, Rrao.class, FrtbInput.class,
            FactorDictionary.class, FrtbChoices.class, FrtbCompare.class, FrtbExamples.class, FrtbParams.class, MethodChoices.class);

    @Test
    void everyPublicMethodIsNamedByACase() {
        // ParametricVar.cov was package-private when the goldens were recorded (made public only for its kernel-helper test); the recorded
        // ParametricVar figures run through it, so no case names it and no golden line is re-recorded for it.
        assertThat(GoldenSupport.uncovered(CLASSES, cases())).as("public methods no golden case names").containsOnly("ParametricVar.cov");
    }

    @Test
    void theGoldenVectorsRecordOrReplayBitForBit() throws Exception {
        List<Case> cs = cases();
        if (Boolean.getBoolean("quant.golden.record")) {
            GoldenSupport.record(FILE, cs);
        }
        List<String> want = GoldenSupport.read(FILE);
        List<String> got = GoldenSupport.lines(cs);
        assertThat(got).hasSameSizeAs(want);
        for (int i = 0; i < want.size(); i++) {
            assertThat(got.get(i)).as("golden line %d (%s)", i, want.get(i).split("\t")[0]).isEqualTo(want.get(i));
        }
    }
}
