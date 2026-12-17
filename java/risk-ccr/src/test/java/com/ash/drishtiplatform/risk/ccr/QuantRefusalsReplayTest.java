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

import com.ash.drishtiplatform.quant.QuantException;
import com.ash.drishtiplatform.quant.exposure.ExposureMath;
import com.ash.drishtiplatform.quant.frtb.FactorDictionary;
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
import java.util.function.Supplier;

/**
 * The refusal vectors of Drishti Quant (M5, gate fix F1): the figures of {@code ExposureMath.mean} and the factor dictionary's refusals
 * (DRS-5322). This is the REPLAY: the vectors were recorded on the unmoved code (commit fae33cf, branch wip/i11-m5-f1-record), where a
 * refusal text started with its code; here the same cases run through Drishti Quant and the platform's one code table ({@link QuantCodes})
 * and every line must be equal, byte for byte. The files are never re-recorded.
 */
class QuantRefusalsReplayTest {

    static final String FILE = "quant-refusals.txt.gz";
    static final String MARKET_FILE = "quant-refusals-market.txt.gz";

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
    void theMeanReplaysByteForByte() throws Exception {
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
