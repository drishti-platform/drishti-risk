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

import com.ash.drishtiplatform.quant.exposure.CsaTerms;
import com.ash.drishtiplatform.quant.exposure.ExposureGrid;
import com.ash.drishtiplatform.quant.exposure.ExposureMath;
import com.ash.drishtiplatform.quant.exposure.ExposureWhatIfMath;
import com.ash.drishtiplatform.quant.exposure.LimitMeasure;
import com.ash.drishtiplatform.quant.exposure.TenorBucket;
import static com.ash.drishtiplatform.quant.GoldenSupport.c;
import static org.assertj.core.api.Assertions.assertThat;

import com.ash.drishtiplatform.quant.GoldenSupport.Case;
import com.ash.drishtiplatform.quant.simm.Simm;
import com.ash.drishtiplatform.quant.simm.SimmChoices;
import com.ash.drishtiplatform.quant.simm.SimmCompare;
import com.ash.drishtiplatform.quant.simm.SimmExamples;
import com.ash.drishtiplatform.quant.simm.SimmInput;
import com.ash.drishtiplatform.quant.simm.SimmMath;
import com.ash.drishtiplatform.quant.simm.SimmParams;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.SplittableRandom;
import java.util.function.Supplier;
import org.junit.jupiter.api.Test;

/**
 * The golden vectors of the counterparty half of Drishti Quant (M5, R0), recorded on the code BEFORE it moved into {@code risk-quant}: the
 * exposure statistics (grid, CSA terms, exposure, EE/PFE/EPE/EEPE, trade shares, the what-if arithmetic, limit measures, tenor buckets) and
 * SIMM (parameters, the run, the comparison, the maths, the choices). After the move the same cases must give the same bits
 * ({@code -Dquant.golden.record=true} records, anything else replays). Every public method of those classes is named by at least one case.
 */
public class QuantGoldenCcrTest {

    static final String FILE = "quant-ccr.txt.gz";
    static final LocalDate BD = LocalDate.of(2026, 1, 2);
    static final int P = 200;

    // ---- inputs: SplittableRandom(20261214) only ----------------------------------------------------------------------------------

    /** A n-value random walk-ish matrix, Gaussian x scale. */
    static double[] gauss(int n, long salt, double scale, double shift) {
        SplittableRandom r = new SplittableRandom(20261214L + salt);
        double[] v = new double[n];
        for (int i = 0; i < n; i++) {
            double u1 = 1 - r.nextDouble();
            double u2 = r.nextDouble();
            v[i] = shift + Math.sqrt(-2 * Math.log(u1)) * Math.cos(2 * Math.PI * u2) * scale;
        }
        return v;
    }

    /** Twelve dates: look-back and primary points interleaved (L P L P ...). */
    static ExposureGrid grid() {
        List<LocalDate> dates = new ArrayList<>();
        List<String> roles = new ArrayList<>();
        List<Integer> lb = new ArrayList<>();
        int[] days = {20, 30, 85, 91, 170, 182, 260, 273, 350, 365, 720, 730};
        for (int k = 0; k < 12; k++) {
            dates.add(BD.plusDays(days[k]));
            roles.add(k % 2 == 0 ? "LOOKBACK" : "PRIMARY");
            lb.add(k % 2 == 0 ? k + 1 : -1);
        }
        return ExposureGrid.of(BD, dates, roles, lb, null);
    }

    static double[] times(ExposureGrid g) {
        double[] t = new double[g.primaryCount()];
        for (int i = 0; i < t.length; i++) {
            t[i] = g.time(g.primaryAt(i));
        }
        return t;
    }

    static final List<CsaTerms> CSAS = List.of(CsaTerms.NONE, new CsaTerms("CSA-A", 50, 30, 5, 8, 10, 0, 10, 1, true, 20, 5),
            new CsaTerms("CSA-B", 0, 0, 0, 0, 0, 25, 10, 2, true, 0, 0), new CsaTerms("CSA-C", 10, 10, 1, 1, 5, 0, 5, 1, false, 0, 3));

    static List<Case> cases() {
        List<Case> cs = new ArrayList<>();
        exposure(cs);
        whatIf(cs);
        small(cs);
        simm(cs);
        return cs;
    }

    static void add(List<Case> cs, String id, String methods, Supplier<Object> out) {
        cs.add(c(id, methods, out));
    }

    // ---- exposure ------------------------------------------------------------------------------------------------------------------

    static void exposure(List<Case> cs) {
        ExposureGrid g = grid();
        double[] t = times(g);
        double[] v = gauss(12 * P, 1, 40, 5);
        int gp = g.primaryCount();
        add(cs, "grid", "ExposureGrid.of ExposureGrid.businessDate ExposureGrid.size ExposureGrid.date ExposureGrid.primary ExposureGrid.lookbackOf "
                + "ExposureGrid.lookbackFor ExposureGrid.primaries ExposureGrid.primaryCount ExposureGrid.primaryAt ExposureGrid.primaryIndex "
                + "ExposureGrid.time ExposureGrid.tenor ExposureGrid.describe ExposureGrid.fromDescription", () -> {
            List<Object> out = new ArrayList<>();
            out.add(g.businessDate());
            out.add(g.size());
            out.add(g.primaries());
            out.add(g.primaryCount());
            out.add(g.describe());
            out.add(ExposureGrid.fromDescription(g.describe()).describe());
            for (int k = 0; k < g.size(); k++) {
                out.add(g.date(k));
                out.add(g.primary(k));
                out.add(g.lookbackOf(k));
                out.add(g.lookbackFor(k));
                out.add(g.time(k));
                out.add(g.tenor(k));
                if (g.primary(k)) {
                    out.add(g.primaryIndex(k));
                }
            }
            for (int i = 0; i < g.primaryCount(); i++) {
                out.add(g.primaryAt(i));
            }
            return out;
        });
        for (ExposureMath.Model model : ExposureMath.Model.values()) {
            for (int ci = 0; ci < CSAS.size(); ci++) {
                CsaTerms csa = CSAS.get(ci);
                String k = model + "-csa" + ci;
                add(cs, "exposure-" + k, "ExposureMath.exposure ExposureMath.currentExposure", () -> new Object[] {ExposureMath.exposure(v, g, P, csa, model),
                    ExposureMath.currentExposure(12.5, csa, model), ExposureMath.currentExposure(-3, csa, model)});
                add(cs, "csa-" + k, "CsaTerms.present CsaTerms.target CsaTerms.called CsaTerms.holding", () -> {
                    List<Double> out = new ArrayList<>();
                    for (int i = -20; i <= 20; i++) {
                        double x = i * 7.3;
                        out.add(csa.target(x));
                        out.add(csa.called(x));
                    }
                    return new Object[] {csa.present(), out, csa.holding(15, 2), csa.holding(-5, 0)};
                });
                for (ExposureMath.Rule rule : ExposureMath.Rule.values()) {
                    add(cs, "stats-" + k + "-" + rule, "ExposureMath.statistics ExposureMath.positive ExposureMath.negative ExposureMath.addInto "
                            + "ExposureMath.Stats.at", () -> {
                        double[][] enc = ExposureMath.exposure(v, g, P, csa, model);
                        double[] pos = ExposureMath.positive(v, g, P);
                        double[] neg = ExposureMath.negative(v, g, P);
                        double[] acc = new double[gp * P];
                        ExposureMath.addInto(acc, pos);
                        ExposureMath.addInto(acc, neg);
                        ExposureMath.Stats s = ExposureMath.statistics(enc[0], enc[1], pos, t, P, 1.0, new double[] {0.95, 0.99}, 12.5, rule);
                        ExposureMath.Stats s2 = ExposureMath.statistics(enc[0], enc[1], null, t, P, 2.0, new double[] {0.9}, 0, rule);
                        return new Object[] {pos, neg, acc, s, s.at(0.99), s.at(0.5), s2, s2.at(0.9)};
                    });
                }
            }
        }
        add(cs, "quantile-rank", "ExposureMath.rank ExposureMath.quantileSorted ExposureMath.sortedRow ExposureMath.order ExposureMath.window "
                + "ExposureMath.meanOver ExposureMath.scale ExposureMath.tradeShare ExposureMath.Model.of ExposureMath.Model.text", () -> {
            List<Object> out = new ArrayList<>();
            for (int p : new int[] {1, 7, 100, P}) {
                for (double q : new double[] {0.5, 0.9, 0.95, 0.975, 0.99, 0.999}) {
                    out.add(ExposureMath.rank(p, q));
                }
            }
            double[] row = ExposureMath.sortedRow(v, 3, P);
            for (double q : new double[] {0.5, 0.9, 0.95, 0.99, 0.999}) {
                for (ExposureMath.Rule rule : ExposureMath.Rule.values()) {
                    out.add(ExposureMath.quantileSorted(row, q, rule));
                }
            }
            out.add(ExposureMath.quantileSorted(new double[0], 0.9, ExposureMath.Rule.KTH));
            out.add(row);
            out.add(ExposureMath.order(v, 5, P));
            out.add(ExposureMath.window(v, 5, P, 0.95, 9));
            out.add(ExposureMath.window(v, 5, P, 0.99, 0));
            double[] part = gauss(12 * P, 2, 10, 1);
            int[] paths = ExposureMath.window(v, 5, P, 0.95, 9);
            out.add(ExposureMath.meanOver(part, 5, P, paths));
            out.add(ExposureMath.meanOver(part, 5, P, new int[0]));
            out.add(ExposureMath.scale(100, 40));
            out.add(ExposureMath.scale(100, 0));
            double[][] enc = ExposureMath.exposure(v, g, P, CSAS.get(1), ExposureMath.Model.LAGGED);
            out.add(ExposureMath.tradeShare(part, v, enc[0], enc[2], 5, g, P));
            for (String m : new String[] {"lagged", "current", "none", "bogus", null}) {
                out.add(attempt(() -> ExposureMath.Model.of(m)));
            }
            for (ExposureMath.Model m : ExposureMath.Model.values()) {
                out.add(m.text());
            }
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

    // ---- what-if -------------------------------------------------------------------------------------------------------------------

    static void whatIf(List<Case> cs) {
        ExposureGrid g = grid();
        double[] t = times(g);
        for (ExposureMath.Model model : ExposureMath.Model.values()) {
            for (ExposureMath.Rule rule : ExposureMath.Rule.values()) {
                add(cs, "whatif-" + model + "-" + rule, "ExposureWhatIfMath.of", () -> {
                    Map<String, ExposureWhatIfMath.NettingSet> sets = new LinkedHashMap<>();
                    double[] e = new double[g.primaryCount() * P];
                    double[] n = new double[e.length];
                    double ce = 0;
                    for (int s = 0; s < 3; s++) {
                        CsaTerms csa = CSAS.get(s + 1 - (s == 2 ? 3 : 0));
                        double[] v = gauss(12 * P, 100 + s, 30, 3);
                        double[][] enc = ExposureMath.exposure(v, g, P, csa, model);
                        double ces = ExposureMath.currentExposure(4.0 + s, csa, model);
                        ExposureMath.addInto(e, enc[0]);
                        ExposureMath.addInto(n, enc[1]);
                        ce += ces;
                        sets.put("NS" + s, new ExposureWhatIfMath.NettingSet("NS" + s, v, enc[0], enc[1], csa, 4.0 + s, ces));
                    }
                    List<ExposureWhatIfMath.Candidate> cands = List.of(
                            new ExposureWhatIfMath.Candidate("c1", "candidate 1", "NS0", gauss(12 * P, 200, 15, 1), 1.5, 3.0),
                            new ExposureWhatIfMath.Candidate("c2", "candidate 2", "NS1", gauss(12 * P, 201, 12, -1), Double.NaN, 1.0),
                            new ExposureWhatIfMath.Candidate("c3", "candidate 3", "", gauss(12 * P, 202, 20, 2), 0.7, 5.0));
                    ExposureWhatIfMath.Scope scope = new ExposureWhatIfMath.Scope(e, n, ce, 2.0);
                    return new Object[] {ExposureWhatIfMath.of(scope, sets, cands, g, P, t, 0.95, model, rule, "SCOPE"),
                        attempt(() -> ExposureWhatIfMath.of(scope, sets, List.of(new ExposureWhatIfMath.Candidate("x", "bad", "NOPE", new double[12 * P], 0, 1)),
                                g, P, t, 0.95, model, rule, "SCOPE")),
                        attempt(() -> ExposureWhatIfMath.of(scope, sets, List.of(new ExposureWhatIfMath.Candidate("x", "short", "", new double[5], 0, 1)),
                                g, P, t, 0.95, model, rule, "SCOPE"))};
                });
            }
        }
    }

    // ---- limit measures, tenor buckets ---------------------------------------------------------------------------------------------

    static void small(List<Case> cs) {
        ExposureGrid g = grid();
        double[] t = times(g);
        double[] v = gauss(12 * P, 1, 40, 5);
        add(cs, "limit-measure", "LimitMeasure.of LimitMeasure.profiled LimitMeasure.column LimitMeasure.value", () -> {
            double[][] enc = ExposureMath.exposure(v, g, P, CSAS.get(1), ExposureMath.Model.LAGGED);
            ExposureMath.Stats s = ExposureMath.statistics(enc[0], enc[1], null, t, P, 1.0, new double[] {0.95}, 7, ExposureMath.Rule.KTH);
            List<Object> out = new ArrayList<>();
            for (String stored : new String[] {"Peak PFE 95%", "PFE 99", "PFE", null, "EEPE", "EPE", "Peak EE", "EE", "gibberish", "PFE 20"}) {
                LimitMeasure m = LimitMeasure.of(stored, 0.95);
                out.add(m);
                if (m != null) {
                    out.add(m.profiled());
                    out.add(m.column());
                    out.add(m.value(s));
                }
            }
            return out;
        });
        add(cs, "tenor-bucket", "TenorBucket.of TenorBucket.holds", () -> {
            List<Object> out = new ArrayList<>();
            for (String n : new String[] {"0-1Y", "1-5Y", "5Y+", "3M-6M", "10D-2W", "bogus", null}) {
                TenorBucket b = TenorBucket.of(n, 1000);
                out.add(b);
                if (b != null) {
                    for (double x : new double[] {0, 0.0833, 0.5, 1, 3, 5, 10}) {
                        out.add(b.holds(x));
                    }
                }
            }
            return out;
        });
    }

    // ---- SIMM ----------------------------------------------------------------------------------------------------------------------

    static byte[] toy() {
        try {
            Path here = Path.of(System.getProperty("user.dir"), "src", "test", "resources", "simm", "simm-toy.yaml");
            Path other = Path.of(System.getProperty("user.dir")).resolveSibling("risk-ccr").resolve("src/test/resources/simm/simm-toy.yaml");
            return Files.readAllBytes(Files.exists(here) ? here : other);
        } catch (IOException e) {
            throw new java.io.UncheckedIOException(e);
        }
    }

    static SimmInput random() {
        SplittableRandom r = new SplittableRandom(20261214L);
        List<SimmInput.Trade> ts = new ArrayList<>();
        List<SimmInput.Element> es = new ArrayList<>();
        String[] ccys = {"USD", "EUR", "JPY"};
        String[] tenors = {"3m", "1y", "2y", "5y", "10y"};
        for (int i = 0; i < 6; i++) {
            ts.add(new SimmInput.Trade("RND-" + i, i % 2 == 0 ? "RatesFX" : "Credit", Map.of("PRODUCT_GROUP", i % 2 == 0 ? "RatesFX" : "Credit")));
            for (String c : ccys) {
                for (String tn : tenors) {
                    if (r.nextInt(3) == 0) {
                        es.add(new SimmInput.Element(i, SimmExamples.irCurve(c, tn, "1"), "DV01", (r.nextDouble() - 0.5) * 2e4, Double.NaN));
                    }
                }
                if (r.nextInt(2) == 0) {
                    es.add(new SimmInput.Element(i, SimmExamples.fxSpot(c), "DELTA", (r.nextDouble() - 0.5) * 4e4, Double.NaN));
                }
                if (r.nextInt(2) == 0) {
                    es.add(new SimmInput.Element(i, SimmExamples.irVol(c, "1y"), "VEGA", (r.nextDouble() - 0.5) * 3e3, 0.1 + r.nextDouble() * 0.2));
                }
            }
            for (String iss : new String[] {"ISS-A", "ISS-B"}) {
                es.add(new SimmInput.Element(i, SimmExamples.credit(iss, "1", "5y"), "CS01", (r.nextDouble() - 0.5) * 6e3, Double.NaN));
            }
        }
        SimmInput.AddOns add = new SimmInput.AddOns(1000, Map.of("RatesFX", 1.2, "Credit", 1.1), Map.of("RatesFX", 0.001),
                List.of(new SimmInput.Line("RND-0", "RatesFX", 5e6)));
        return new SimmInput(ts, es, "USD", add, 1e6);
    }

    static Map<String, SimmInput> inputs() {
        Map<String, SimmInput> m = new LinkedHashMap<>();
        m.put("worked", SimmExamples.worked());
        m.put("case6Bucket", SimmExamples.case6Bucket());
        m.put("case6Product", SimmExamples.case6Product());
        m.put("case11", SimmExamples.case11());
        m.put("swaption", SimmExamples.swaption());
        m.put("together", SimmExamples.together());
        m.put("random", random());
        return m;
    }

    static List<SimmChoices> choices() {
        List<SimmChoices> out = new ArrayList<>();
        out.add(SimmChoices.defaults());
        out.addAll(SimmChoices.defaults().alternatives());
        return out;
    }

    static void simm(List<Case> cs) {
        byte[] toy = toy();
        SimmParams p = SimmParams.parse(toy, Map.of(), com.ash.drishtiplatform.api.engine.text.StrictYaml::read);
        add(cs, "simm-params", "SimmParams.parse SimmParams.lenient SimmParams.v SimmParams.has SimmParams.note SimmParams.values SimmParams.problems "
                + "SimmParams.complete SimmParams.group SimmParams.groupMembers SimmParams.fxGroup SimmParams.vegaRiskWeightKey SimmParams.describe "
                + "Simm.psi Simm.psiKey Simm.fxRiskWeightKey", () -> {
            List<Object> out = new ArrayList<>();
            out.add(p);
            out.add(p.values());
            out.add(p.problems());
            out.add(p.complete());
            out.add(p.describe());
            out.add(p.v(SimmParams.ONE));
            for (String k : p.values().keySet()) {
                out.add(p.v(k));
                out.add(p.has(k));
                out.add(p.note(k));
            }
            out.add(p.has("nope"));
            out.add(attempt(() -> p.v("nope")));
            for (String cls : new String[] {"InterestRate", "FX", "Equity"}) {
                out.add(p.groupMembers(cls));
                for (String ccy : new String[] {"USD", "EUR", "JPY", "xyz", null}) {
                    out.add(p.group(cls, ccy));
                }
            }
            for (String ccy : new String[] {"USD", "BRL", null}) {
                out.add(p.fxGroup(ccy));
                out.add(Simm.fxRiskWeightKey(p, ccy, "USD"));
            }
            out.add(p.vegaRiskWeightKey("InterestRate", "1"));
            out.add(p.vegaRiskWeightKey("Equity", "3"));
            out.add(Simm.psi(p));
            out.add(Simm.psiKey(1, 2));
            out.add(SimmParams.parse(toy, Map.of("InterestRate.across-currencies", "0.2"), com.ash.drishtiplatform.api.engine.text.StrictYaml::read));
            out.add(SimmParams.lenient(toy, com.ash.drishtiplatform.api.engine.text.StrictYaml::read));
            out.add(attempt(() -> SimmParams.parse("version: X\n".getBytes(java.nio.charset.StandardCharsets.UTF_8), Map.of(), com.ash.drishtiplatform.api.engine.text.StrictYaml::read)));
            return out;
        });
        for (Map.Entry<String, SimmInput> en : inputs().entrySet()) {
            for (SimmChoices ch : choices()) {
                for (boolean post : new boolean[] {false, true}) {
                    String id = "simm-" + en.getKey() + "-" + ch.concentration() + ch.hvr() + "-" + (post ? "post" : "collect");
                    add(cs, id, "Simm.run Simm.Result.regulatory Simm.Result.charge Simm.Result.product Simm.Risk.id Simm.Charge.core Simm.Charge.residualBucket "
                            + "Simm.ClassIm.im Simm.AddOn.total Simm.Corr.value SimmInput.AddOns.none SimmInput.Factor.issuer SimmInput.Factor.years", () -> {
                        Simm.Result r = Simm.run(en.getValue(), p, ch, post);
                        List<Object> out = new ArrayList<>();
                        out.add(r);
                        out.add(r.regulatory());
                        for (Simm.Charge c : r.charges()) {
                            out.add(r.charge(c.productClass, c.riskClass, c.measure));
                            out.add(c.core());
                            out.add(c.residualBucket());
                        }
                        out.add(r.charge("Nope", "Nope", "Nope"));
                        for (Simm.ProductIm pi : r.products()) {
                            out.add(r.product(pi.productClass()));
                        }
                        out.add(r.product("Nope"));
                        for (Simm.Risk k : r.risks()) {
                            out.add(k.id());
                        }
                        for (Simm.ClassIm ci : r.classes()) {
                            out.add(ci.im());
                        }
                        out.add(r.addOn().total());
                        out.add(r.input().addOns().none());
                        for (SimmInput.Element e : r.input().elements()) {
                            if (e.factor() != null) {
                                out.add(e.factor().issuer());
                                out.add(e.factor().years());
                            }
                        }
                        for (Simm.Corr cr : List.of(new Simm.Corr(SimmParams.ONE, SimmParams.ONE, false), new Simm.Corr(SimmParams.ONE, SimmParams.ONE, true))) {
                            out.add(cr.value(p));
                        }
                        return out;
                    });
                }
            }
        }
        add(cs, "simm-examples", "SimmExamples.irCurve SimmExamples.irVol SimmExamples.fxSpot SimmExamples.credit SimmExamples.worked "
                + "SimmExamples.case6Bucket SimmExamples.case6Product SimmExamples.case11 SimmExamples.swaption SimmExamples.together",
                () -> new Object[] {SimmExamples.irCurve("USD", "5y", "1"), SimmExamples.irVol("EUR", "1y"), SimmExamples.fxSpot("JPY"),
                    SimmExamples.credit("ISS-Q", "3", "10y"), inputs()});
        add(cs, "simm-factor-years", "SimmInput.Factor.years", () -> {
            List<Object> out = new ArrayList<>();
            for (String l : new String[] {"5y", "6m", "2w", "30d", "x", "", null, "10Y"}) {
                out.add(SimmInput.Factor.years(l));
            }
            return out;
        });
        add(cs, "simm-compare", "SimmCompare.compare", () -> {
            List<Object> out = new ArrayList<>();
            SimmInput in = SimmExamples.together();
            Simm.Result base = Simm.run(in, p, SimmChoices.defaults(), false);
            for (SimmChoices alt : SimmChoices.defaults().alternatives()) {
                out.add(SimmCompare.compare(base, Simm.run(in, p, alt, false), alt.key()));
            }
            return out;
        });
        add(cs, "simm-math", "SimmMath.concentration SimmMath.bucketK SimmMath.productClass SimmMath.capped SimmMath.acrossBuckets SimmMath.ratio "
                + "SimmMath.scaling SimmMath.theta SimmMath.lambda SimmMath.curvature", () -> {
            List<Object> out = new ArrayList<>();
            double[] ws = {-4e5, 1e5, 2.5e5};
            double[] cr = {1.2, 1.0, 1.5};
            double[][] rho = {{1, 0.4, 0.2}, {0.4, 1, 0.3}, {0.2, 0.3, 1}};
            out.add(SimmMath.concentration(-3000, 1000));
            out.add(SimmMath.concentration(500, 1000));
            out.add(SimmMath.concentration(5, 0));
            out.add(SimmMath.bucketK(ws, cr, rho, false));
            out.add(SimmMath.bucketK(ws, cr, rho, true));
            out.add(SimmMath.productClass(new double[] {50_000, 30_000}, new double[][] {{1, 0.3}, {0.3, 1}}));
            out.add(SimmMath.capped(5e5, 3e5));
            out.add(SimmMath.capped(-5e5, 3e5));
            out.add(SimmMath.acrossBuckets(new double[] {3e5, 2e5, 1e5}, new double[] {2e5, -1e5, 4e4}, rho, new double[][] {{1, 0.5, 0.5}, {0.5, 1, 0.5}, {0.5, 0.5, 1}}));
            out.add(SimmMath.ratio(3, 4));
            out.add(SimmMath.ratio(3, 0));
            for (double y : new double[] {0.25, 1, 5, 30}) {
                out.add(SimmMath.scaling(y));
            }
            for (double[] x : new double[][] {{10, 100}, {-10, 100}, {0, 0}, {50, 50}}) {
                double th = SimmMath.theta(x[0], x[1]);
                out.add(th);
                double l = SimmMath.lambda(th);
                out.add(l);
                out.add(SimmMath.curvature(x[0], l, 40));
            }
            return out;
        });
        add(cs, "simm-choices", "SimmChoices.defaults SimmChoices.concentrationOn SimmChoices.hvrOn SimmChoices.get SimmChoices.with SimmChoices.of "
                + "SimmChoices.switches MethodChoices.asMap MethodChoices.changed MethodChoices.regulatory MethodChoices.alternatives MethodChoices.key "
                + "MethodChoices.pick", () -> {
            List<Object> out = new ArrayList<>();
            SimmChoices d = SimmChoices.defaults();
            out.add(d.switches());
            for (com.ash.drishtiplatform.quant.method.MethodChoices.Switch s : d.switches()) {
                out.add(d.get(s.name()));
            }
            out.add(d.concentrationOn());
            out.add(d.hvrOn());
            out.add(d.regulatory());
            out.add(d.asMap());
            out.add(d.changed());
            out.add(d.key());
            SimmChoices e = d.with("concentration", "off").with("hvr", "off");
            out.add(e.concentrationOn());
            out.add(e.hvrOn());
            out.add(e.changed());
            out.add(e.regulatory());
            out.add(e.key());
            out.add(e.alternatives());
            SimmChoices o = SimmChoices.of(Map.of("hvr", "off"), Map.of("InterestRate.across-currencies", "0.3"));
            out.add(o.key());
            out.add(o.regulatory());
            out.add(o.asMap());
            out.add(attempt(() -> d.with("hvr", "bogus")));
            out.add(attempt(() -> d.with("nope", "x")));
            out.add(attempt(() -> d.get("nope")));
            out.add(attempt(() -> com.ash.drishtiplatform.quant.method.MethodChoices.pick(d.switches(), "hvr", "OFF")));
            return out;
        });
    }

    // ---- the test ------------------------------------------------------------------------------------------------------------------

    static final List<Class<?>> CLASSES = List.of(ExposureMath.class, ExposureWhatIfMath.class, ExposureGrid.class, CsaTerms.class, LimitMeasure.class,
            TenorBucket.class, Simm.class, SimmMath.class, SimmInput.class, SimmChoices.class, SimmCompare.class, SimmExamples.class, SimmParams.class);

    @Test
    void everyPublicMethodIsNamedByACase() throws Exception {
        assertThat(GoldenSupport.uncovered(CLASSES, cases(), "quant-refusals.txt.gz")).as("public methods no golden case names").isEmpty();
    }

    /**
     * The replay of every recorded line, byte for byte. It runs from risk-ccr ({@code QuantGoldenCcrReplayTest}), which sees the platform's
     * code table: one recorded line holds a DRS- refusal text. {@code -Dquant.golden.record=true} records.
     */
    public static void replay() throws Exception {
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
