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

import static org.junit.jupiter.api.Assertions.*;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import com.ash.drishtiplatform.math.core.MathException;
import com.ash.drishtiplatform.math.core.Vec;

/** The weighted-scenario functions absorbed from Drishti Math (the test methods and their numpy reference rows, assertions unchanged). */
class WeightedVarTest {

    private static final List<Map<String, Object>> ROWS = read();

    @SuppressWarnings("unchecked")
    private static List<Map<String, Object>> read() {
        try (var in = WeightedVarTest.class.getResourceAsStream("/var/forms.jsonl")) {
            ObjectMapper m = new ObjectMapper();
            List<Map<String, Object>> out = new ArrayList<>();
            for (String line : new String(in.readAllBytes(), StandardCharsets.UTF_8).split("\n")) {
                if (!line.isBlank()) {
                    out.add(m.readValue(line, Map.class));
                }
            }
            return out;
        } catch (java.io.IOException e) {
            throw new IllegalStateException(e);
        }
    }

    static double num(Object o) {
        return ((Number) o).doubleValue();
    }

    static double[] arr(Object o) {
        return ((List<?>) o).stream().mapToDouble(x -> ((Number) x).doubleValue()).toArray();
    }

    private static List<Map<String, Object>> rows(String k) {
        return ROWS.stream().filter(r -> r.get("k").equals(k)).toList();
    }

    private static void near(double expected, double actual, double rel, String what) {
        assertEquals(expected, actual, rel * Math.max(1, Math.abs(expected)), what + ": " + expected + " vs " + actual);
    }

    @Test
    void equalWeightsGiveTheKthWorstAndTheFractionalTail() {
        double[] x = new double[20];
        for (int i = 0; i < 20; i++) {
            x[i] = (i * 7 % 20) - 10.0;
        }
        double[] eq = new double[20];
        java.util.Arrays.fill(eq, 1.0 / 20);
        Vec pnl = Vec.of(x);
        assertEquals(9.0, WeightedVar.weightedValueAtRisk(pnl, Vec.of(eq), 0.9), 1e-15);
        assertEquals(9.5, WeightedVar.weightedExpectedShortfall(pnl, Vec.of(eq), 0.9), 1e-12);
        assertEquals(8.0, WeightedVar.weightedValueAtRisk(pnl, Vec.of(eq), 0.875), 1e-15);
        assertEquals((10 + 9 + 0.5 * 8) / 2.5, WeightedVar.weightedExpectedShortfall(pnl, Vec.of(eq), 0.875), 1e-12);
    }

    @Test
    void weightedAgainstNumpy() {
        int checked = 0;
        for (Map<String, Object> r : rows("wvar")) {
            Vec pnl = Vec.of(arr(r.get("pnl")));
            Vec w = Vec.of(arr(r.get("w")));
            double c = num(r.get("c"));
            near(num(r.get("var")), WeightedVar.weightedValueAtRisk(pnl, w, c), 1e-13, r.get("name") + " var@" + c);
            near(num(r.get("es")), WeightedVar.weightedExpectedShortfall(pnl, w, c), 1e-12, r.get("name") + " es@" + c);
            checked++;
        }
        assertEquals(6, checked);
    }

    @Test
    void ageWeights() {
        Map<String, Object> r = rows("age").get(0);
        double[] w = WeightedVar.ageWeights(10, 0.9);
        double[] ref = arr(r.get("w"));
        double s = 0;
        for (int i = 0; i < 10; i++) {
            near(ref[i], w[i], 1e-14, "weight " + i);
            s += w[i];
        }
        assertEquals(1.0, s, 1e-14);
        assertTrue(w[9] > w[0], "the newest scenario weighs most");
        assertArrayEquals(new double[] {0.25, 0.25, 0.25, 0.25}, WeightedVar.ageWeights(4, 1.0));
        assertThrows(MathException.class, () -> WeightedVar.ageWeights(4, 0));
    }

    @Test
    void volatilityScaling() {
        double[] out = WeightedVar.volatilityScaled(Vec.of(-2, 3, 4), Vec.of(1, 3, 2), 1.5);
        assertArrayEquals(new double[] {-3, 1.5, 3}, out, 1e-15);
        assertThrows(MathException.class, () -> WeightedVar.volatilityScaled(Vec.of(1), Vec.of(0), 1));
        assertThrows(MathException.class, () -> WeightedVar.volatilityScaled(Vec.of(1, 2), Vec.of(1), 1));
    }

    @Test
    void refusalsAreInWords() {
        Vec ok = Vec.of(1, 2, 3);
        assertThrows(MathException.class, () -> WeightedVar.weightedValueAtRisk(ok, Vec.of(1, -1, 1), 0.9));
        assertThrows(MathException.class, () -> WeightedVar.weightedValueAtRisk(ok, Vec.of(0, 0, 0), 0.9));
        assertThrows(MathException.class, () -> WeightedVar.weightedValueAtRisk(ok, Vec.of(1, 1), 0.9));
        assertThrows(MathException.class, () -> WeightedVar.weightedValueAtRisk(ok, Vec.of(1, 1, 1), 1.0));
        MathException e = assertThrows(MathException.class, () -> WeightedVar.weightedValueAtRisk(Vec.of(1, Double.NaN, 3), Vec.of(1, 1, 1), 0.9));
        assertTrue(e.getMessage().contains("NaN"), e.getMessage());
    }
}
