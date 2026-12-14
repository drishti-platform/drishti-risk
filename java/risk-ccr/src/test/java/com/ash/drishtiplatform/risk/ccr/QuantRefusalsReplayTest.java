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
package com.ash.drishtiplatform.risk.ccr;

import static org.assertj.core.api.Assertions.assertThat;

import com.ash.drishtiplatform.api.engine.text.StrictYaml;
import com.ash.drishtiplatform.quant.QuantException;
import com.ash.drishtiplatform.quant.exposure.ExposureMath;
import com.ash.drishtiplatform.quant.frtb.FactorDictionary;
import com.ash.drishtiplatform.quant.simm.Simm;
import com.ash.drishtiplatform.quant.simm.SimmChoices;
import com.ash.drishtiplatform.quant.simm.SimmExamples;
import com.ash.drishtiplatform.quant.simm.SimmInput;
import com.ash.drishtiplatform.quant.simm.SimmParams;
import com.ash.drishtiplatform.risk.kernel.QuantCodes;
import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.zip.GZIPInputStream;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.function.Supplier;

/**
 * The refusal vectors of Drishti Quant's SIMM half (M5, gate fix F1): one case per branch of {@code Simm.run} that leaves an element out
 * (every DRS-5331 and DRS-5336 text it can reach), the refusals of {@code SimmParams} (DRS-5333) and the figures of
 * {@code ExposureMath.mean}. This is the REPLAY: the vectors were recorded on the unmoved code (commit fae33cf, branch wip/i11-m5-f1-record),
 * where a refusal text started with its code; here the same cases run through Drishti Quant and the platform's one code table ({@link QuantCodes}) and
 * every line must be equal, byte for byte. The files are never re-recorded.
 */
class QuantRefusalsReplayTest {

    static final String FILE = "quant-refusals.txt.gz";
    static final String MARKET_FILE = "quant-refusals-market.txt.gz";

    private static SimmInput.Trade trade(String id, String pc) {
        return new SimmInput.Trade(id, pc, Map.of("PRODUCT_GROUP", pc));
    }

    private static SimmInput.Factor f(String name, String rc, String type, String bucket, String qualifier, String label1, String label2, String seniority) {
        return new SimmInput.Factor(name, rc, type, bucket, qualifier, label1, label2, seniority);
    }

    private static byte[] toy() {
        try {
            java.nio.file.Path here = java.nio.file.Path.of(System.getProperty("user.dir"), "src", "test", "resources", "simm", "simm-toy.yaml");
            java.nio.file.Path other = java.nio.file.Path.of(System.getProperty("user.dir")).resolveSibling("risk-ccr").resolve("src/test/resources/simm/simm-toy.yaml");
            return java.nio.file.Files.readAllBytes(java.nio.file.Files.exists(here) ? here : other);
        } catch (java.io.IOException e) {
            throw new java.io.UncheckedIOException(e);
        }
    }

    /** The refusals of one run: element, factor, measure, text. */
    private static List<String> refusals(String pc, SimmInput.Factor fa, String measure, double impliedVol, boolean post) {
        List<SimmInput.Trade> ts = List.of(trade("T-REF", pc));
        SimmInput in = new SimmInput(ts, List.of(new SimmInput.Element(0, fa, measure, 1000, impliedVol)), "USD", SimmInput.AddOns.NONE);
        Simm.Result r = Simm.run(in, SimmParams.parse(toy(), Map.of(), StrictYaml::read), SimmChoices.defaults(), post);
        List<String> out = new ArrayList<>();
        for (Simm.Refusal x : r.refusals()) {
            out.add(x.element() + "|" + x.factor() + "|" + x.measure() + "|" + text(x));
        }
        out.add("taken=" + r.risks().size());
        return out;
    }

    private static FactorDictionary.Factor fa(String name, String... sources) {
        return new FactorDictionary.Factor(name, "GIRR", "CURVE", "USD", "OIS", null, "5Y", null, "USD", "1", List.of(sources));
    }

    private static Object attempt(Supplier<Object> s) {
        try {
            return s.get();
        } catch (RuntimeException e) {
            return "!" + cls(e) + ": " + msg(e);
        }
    }

    static List<Case> cases() {
        List<Case> cs = new ArrayList<>();
        String m = "Simm.run Simm.Result.regulatory SimmInput.Factor.years";
        // ---- before the delta and vega switches
        add(cs, "ref-no-factor", m, () -> refusals("RatesFX", null, "DV01", Double.NaN, false));
        add(cs, "ref-no-risk-class", m, () -> refusals("RatesFX", f("X/NONE", "Bogus", "CURVE", "1", "USD", "5y", "OIS", null), "DV01", Double.NaN, false));
        add(cs, "ref-no-risk-class-null", m, () -> refusals("RatesFX", f("X/NULL", null, "CURVE", "1", "USD", "5y", "OIS", null), "DV01", Double.NaN, false));
        add(cs, "ref-no-product-class", m, () -> refusals("Bogus", SimmExamples.irCurve("USD", "5y", "1"), "DV01", Double.NaN, false));
        add(cs, "ref-base-corr-outside-creditq", m, () -> refusals("RatesFX", SimmExamples.irCurve("USD", "5y", "1"), "BASE_CORR", Double.NaN, false));
        // ---- delta: rates
        add(cs, "ref-ir-bucket", m, () -> refusals("RatesFX", SimmExamples.irCurve("USD", "5y", "ZZ"), "DV01", Double.NaN, false));
        add(cs, "ref-ir-tenor", m, () -> refusals("RatesFX", SimmExamples.irCurve("USD", "7x", "1"), "DV01", Double.NaN, false));
        add(cs, "ref-ir-type", m, () -> refusals("RatesFX", f("IR/SPOT/USD", "InterestRate", "SPOT", "1", "USD", "5y", "OIS", null), "DV01", Double.NaN, false));
        // ---- delta: credit
        add(cs, "ref-creditq-type", m, () -> refusals("Credit", f("CR/CURVE/A", "CreditQ", "CURVE", "1", "A", "5y", "CDS", "SENIOR"), "CS01", Double.NaN, false));
        add(cs, "ref-creditnonq-type", m, () -> refusals("Credit", f("CR/CURVE/B", "CreditNonQ", "CURVE", "1", "B", "5y", "CDS", "SENIOR"), "CS01", Double.NaN, false));
        add(cs, "ref-creditq-bucket", m, () -> refusals("Credit", SimmExamples.credit("A", "99", "5y"), "CS01", Double.NaN, false));
        add(cs, "ref-creditq-bucket-null", m, () -> refusals("Credit", SimmExamples.credit("A", null, "5y"), "CS01", Double.NaN, false));
        add(cs, "ref-creditnonq-bucket", m, () -> refusals("Credit", f("CR/SPREAD/B", "CreditNonQ", "SPREAD", "99", "B", "5y", "CDS", "SENIOR"), "CS01", Double.NaN, false));
        add(cs, "ref-credit-tenor", m, () -> refusals("Credit", SimmExamples.credit("A", "1", "7x"), "CS01", Double.NaN, false));
        // ---- delta: equity and commodity
        add(cs, "ref-equity-repo", m, () -> refusals("Equity", f("EQ/REPO/E", "Equity", "REPO", "1", "E", null, null, null), "DELTA", Double.NaN, false));
        add(cs, "ref-equity-type", m, () -> refusals("Equity", f("EQ/PRICE/E", "Equity", "PRICE", "1", "E", null, null, null), "DELTA", Double.NaN, false));
        add(cs, "ref-commodity-type", m, () -> refusals("Commodity", f("CM/SPOT/C", "Commodity", "SPOT", "1", "C", null, null, null), "DELTA", Double.NaN, false));
        add(cs, "ref-equity-bucket", m, () -> refusals("Equity", f("EQ/SPOT/E", "Equity", "SPOT", "99", "E", null, null, null), "DELTA", Double.NaN, false));
        add(cs, "ref-commodity-bucket", m, () -> refusals("Commodity", f("CM/PRICE/C", "Commodity", "PRICE", "99", "C", null, null, null), "DELTA", Double.NaN, false));
        add(cs, "ref-equity-bucket-null", m, () -> refusals("Equity", f("EQ/SPOT/N", "Equity", "SPOT", null, "E", null, null, null), "DELTA", Double.NaN, false));
        // ---- delta: FX
        add(cs, "ref-fx-type", m, () -> refusals("RatesFX", f("FX/CURVE/EUR", "FX", "CURVE", "1", "EUR", null, null, null), "DELTA", Double.NaN, false));
        // ---- vega
        add(cs, "ref-vega-not-vol", m, () -> refusals("RatesFX", SimmExamples.irCurve("USD", "5y", "1"), "VEGA", 0.2, false));
        add(cs, "ref-vega-no-expiry", m, () -> refusals("RatesFX", f("VOL/IR/USD/NONE", "InterestRate", "VOL", "1", "USD", null, null, null), "VEGA", 0.2, false));
        add(cs, "ref-vega-expiry-not-a-tenor", m, () -> refusals("RatesFX", f("VOL/IR/USD/7X", "InterestRate", "VOL", "1", "USD", "7x", null, null), "VEGA", 0.2, false));
        add(cs, "ref-vega-ir-tenor-off-vertex", m, () -> refusals("RatesFX", f("VOL/IR/USD/9Y", "InterestRate", "VOL", "1", "USD", "9y", null, null), "VEGA", 0.2, false));
        add(cs, "ref-vega-ir-no-implied-vol", m, () -> refusals("RatesFX", SimmExamples.irVol("USD", "1y"), "VEGA", Double.NaN, false));
        add(cs, "ref-vega-creditq-bucket", m, () -> refusals("Credit", f("VOL/CR/A", "CreditQ", "VOL", "99", "A", "1y", null, "SENIOR"), "VEGA", 0.2, false));
        add(cs, "ref-vega-creditnonq-bucket", m, () -> refusals("Credit", f("VOL/CR/B", "CreditNonQ", "VOL", "99", "B", "1y", null, "SENIOR"), "VEGA", 0.2, false));
        add(cs, "ref-vega-credit-no-implied-vol", m, () -> refusals("Credit", f("VOL/CR/A", "CreditQ", "VOL", "1", "A", "1y", null, "SENIOR"), "VEGA", Double.NaN, false));
        add(cs, "ref-vega-equity-bucket", m, () -> refusals("Equity", f("VOL/EQ/E", "Equity", "VOL", "99", "E", "1y", null, null), "VEGA", 0.2, false));
        add(cs, "ref-vega-commodity-bucket", m, () -> refusals("Commodity", f("VOL/CM/C", "Commodity", "VOL", "99", "C", "1y", null, null), "VEGA", 0.2, false));
        // ---- the same branches with the counterparty's sign (post)
        add(cs, "ref-post-ir-bucket", m, () -> refusals("RatesFX", SimmExamples.irCurve("USD", "5y", "ZZ"), "DV01", Double.NaN, true));
        add(cs, "ref-post-vega-ir-no-implied-vol", m, () -> refusals("RatesFX", SimmExamples.irVol("USD", "1y"), "VEGA", Double.NaN, true));
        // ---- several refusals in one run keep their order and their element numbers
        add(cs, "ref-several", m, () -> {
            SimmInput in = new SimmInput(List.of(trade("T1", "RatesFX"), trade("T2", "Bogus")), List.of(
                    new SimmInput.Element(0, null, "DV01", 1, Double.NaN),
                    new SimmInput.Element(0, SimmExamples.irCurve("USD", "5y", "ZZ"), "DV01", 2, Double.NaN),
                    new SimmInput.Element(0, SimmExamples.irCurve("USD", "5y", "1"), "DV01", 3, Double.NaN),
                    new SimmInput.Element(1, SimmExamples.irCurve("USD", "5y", "1"), "DV01", 4, Double.NaN),
                    new SimmInput.Element(0, SimmExamples.irVol("USD", "1y"), "VEGA", 5, Double.NaN)), "USD", SimmInput.AddOns.NONE);
            Simm.Result r = Simm.run(in, SimmParams.parse(toy(), Map.of(), StrictYaml::read), SimmChoices.defaults(), false);
            List<String> out = new ArrayList<>();
            for (Simm.Refusal x : r.refusals()) {
                out.add(x.element() + "|" + x.factor() + "|" + x.measure() + "|" + text(x));
            }
            out.add(String.valueOf(r.regulatory()));
            return out;
        });
        // ---- the parameter file's refusals (DRS-5333)
        add(cs, "ref-params", "SimmParams.parse", () -> {
            List<Object> out = new ArrayList<>();
            out.add(attempt(() -> SimmParams.parse("version: X\n".getBytes(java.nio.charset.StandardCharsets.UTF_8), Map.of(), StrictYaml::read)));
            out.add(attempt(() -> SimmParams.parse(new byte[0], Map.of(), StrictYaml::read)));
            return out;
        });
        // ---- ExposureMath.mean: a row's mean over its paths
        add(cs, "mean", "ExposureMath.mean", () -> {
            double[] v = new double[3 * 7];
            for (int k = 0; k < v.length; k++) {
                v[k] = (k * 37 % 11) / 7.0 - 0.3 * k;
            }
            List<Double> out = new ArrayList<>();
            for (int i = 0; i < 3; i++) {
                out.add(ExposureMath.mean(v, i, 7));
            }
            out.add(ExposureMath.mean(v, 0, 0));
            return out;
        });
        return cs;
    }

    static List<Case> marketCases() {
        List<Case> cs = new ArrayList<>();
        String m = "FactorDictionary.size";
        cs.add(c("dict-two-rows", m, () -> attempt(() -> new FactorDictionary(List.of(fa("A"), fa("B"), fa("A")), "v1").size())));
        cs.add(c("dict-two-sources", m, () -> attempt(() -> new FactorDictionary(List.of(fa("A", "S1"), fa("B", "S1")), "v1").size())));
        cs.add(c("dict-many", m, () -> {
            List<FactorDictionary.Factor> rows = new ArrayList<>();
            for (int i = 0; i < 25; i++) {
                rows.add(fa("N" + i));
                rows.add(fa("N" + i));
            }
            return attempt(() -> new FactorDictionary(rows, null).size());
        }));
        cs.add(c("dict-ok", m, () -> new FactorDictionary(List.of(fa("A", "S1"), fa("B", "S2")), "v2").size()));
        return cs;
    }

    private static void add(List<Case> cs, String id, String methods, Supplier<Object> out) {
        cs.add(c(id, methods, out));
    }

    private static String text(Simm.Refusal x) {
        return QuantCodes.text(x);
    }

    private static String cls(RuntimeException e) {
        return e instanceof QuantException ? IllegalArgumentException.class.getName() : e.getClass().getName();
    }

    private static String msg(RuntimeException e) {
        return e instanceof QuantException q ? QuantCodes.message(q) : e.getMessage();
    }

    // ---- the golden-line format of risk-quant's GoldenSupport (the cases here return strings, numbers and lists of them) -------------

    /** One case: an id, the methods it calls and a supplier of one output object. */
    record Case(String id, List<String> methods, Supplier<Object> out) {}

    private static Case c(String id, String methods, Supplier<Object> out) {
        return new Case(id, List.of(methods.split(" ")), out);
    }

    private static String clean(String s) {
        return s.replace("\\", "\\\\").replace("\t", "\\t").replace("\n", "\\n").replace("\r", "\\r").replace(",", "\\c");
    }

    private static void walk(Object o, List<String> out) {
        if (o instanceof Double d) {
            out.add("d:" + String.format("%016x", Double.doubleToRawLongBits(d)));
        } else if (o instanceof Integer || o instanceof Long) {
            out.add("i:" + o);
        } else if (o instanceof List<?> l) {
            for (Object x : l) {
                walk(x, out);
            }
        } else {
            out.add("s:" + clean(String.valueOf(o)));
        }
    }

    private static List<String> lines(List<Case> cases) {
        List<String> out = new ArrayList<>();
        for (Case k : cases) {
            List<String> v = new ArrayList<>();
            walk(k.out().get(), v);
            out.add(k.id() + "\t" + String.join("+", k.methods()) + "\t" + String.join(",", v));
        }
        return out;
    }

    private static List<String> read(String name) throws IOException {
        Path p = Path.of(System.getProperty("user.dir")).resolveSibling("risk-quant").resolve("src/test/resources/golden").resolve(name);
        List<String> out = new ArrayList<>();
        try (BufferedReader r = new BufferedReader(new InputStreamReader(new GZIPInputStream(Files.newInputStream(p)), StandardCharsets.UTF_8))) {
            for (String l; (l = r.readLine()) != null;) {
                out.add(l);
            }
        }
        return out;
    }

    private static void same(List<Case> cases, String file) throws IOException {
        List<String> want = read(file);
        List<String> got = lines(cases);
        assertThat(got).hasSameSizeAs(want);
        for (int i = 0; i < want.size(); i++) {
            assertThat(got.get(i)).as("refusal line %d (%s)", i, want.get(i).split("\t")[0]).isEqualTo(want.get(i));
        }
    }

    @Test
    void theSimmRefusalsAndTheMeanReplayByteForByte() throws Exception {
        same(cases(), FILE);
    }

    @Test
    void theFactorDictionaryRefusalsReplayByteForByte() throws Exception {
        same(marketCases(), MARKET_FILE);
    }

    @Test
    void theRecordedFilesCarryEveryCodeTheTableMaps() throws Exception {
        List<String> all = new ArrayList<>(read(FILE));
        all.addAll(read(MARKET_FILE));
        for (QuantException.Reason r : QuantException.Reason.values()) {
            assertThat(all).as("a recorded line with " + QuantCodes.code(r)).anyMatch(l -> l.contains(QuantCodes.code(r) + " "));
        }
    }

}
