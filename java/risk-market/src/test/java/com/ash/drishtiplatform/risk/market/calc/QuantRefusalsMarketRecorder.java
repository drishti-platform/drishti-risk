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

import com.ash.drishtiplatform.risk.market.frtb.calc.FactorDictionary;
import static org.assertj.core.api.Assertions.assertThat;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.function.Supplier;

/**
 * The refusal vectors of Drishti Quant's FRTB half (M5, gate fix F1): the factor dictionary's refusal (DRS-5322): a name in two rows, a
 * source name that maps to two factors, and more than twenty problems (the list is cut at twenty). This class is the RECORDER: it ran on the unmoved code (commit fae33cf).
 */
class QuantRefusalsMarketRecorder {

    static final String FILE = "quant-refusals-market.txt.gz";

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

    static List<GoldenSupport.Case> cases() {
        List<GoldenSupport.Case> cs = new ArrayList<>();
        String m = "FactorDictionary.size";
        cs.add(GoldenSupport.c("dict-two-rows", m, () -> attempt(() -> new FactorDictionary(List.of(fa("A"), fa("B"), fa("A")), "v1").size())));
        cs.add(GoldenSupport.c("dict-two-sources", m, () -> attempt(() -> new FactorDictionary(List.of(fa("A", "S1"), fa("B", "S1")), "v1").size())));
        cs.add(GoldenSupport.c("dict-many", m, () -> {
            List<FactorDictionary.Factor> rows = new ArrayList<>();
            for (int i = 0; i < 25; i++) {
                rows.add(fa("N" + i));
                rows.add(fa("N" + i));
            }
            return attempt(() -> new FactorDictionary(rows, null).size());
        }));
        cs.add(GoldenSupport.c("dict-ok", m, () -> new FactorDictionary(List.of(fa("A", "S1"), fa("B", "S2")), "v2").size()));
        return cs;
    }

    private static String cls(RuntimeException e) {
        return e.getClass().getName();
    }

    private static String msg(RuntimeException e) {
        return e.getMessage();
    }

    @Test
    void recordsTheRefusalVectors() throws Exception {
        List<GoldenSupport.Case> cs = cases();
        GoldenSupport.record(FILE, cs);
        List<String> want = GoldenSupport.read(FILE);
        assertThat(GoldenSupport.lines(cs)).isEqualTo(want);
        assertThat(want).anyMatch(l -> l.contains("DRS-5322 "));
    }

}
