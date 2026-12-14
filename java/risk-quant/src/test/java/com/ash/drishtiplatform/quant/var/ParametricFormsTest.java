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
import com.ash.drishtiplatform.math.core.Mat;
import com.ash.drishtiplatform.math.core.MathException;
import com.ash.drishtiplatform.math.core.Vec;
import com.ash.drishtiplatform.math.stats.distribution.Distributions;

/** The distribution forms absorbed from Drishti Math (the test methods and their scipy reference rows, assertions unchanged). */
class ParametricFormsTest {

    private static final List<Map<String, Object>> ROWS = read();

    @SuppressWarnings("unchecked")
    private static List<Map<String, Object>> read() {
        try (var in = ParametricFormsTest.class.getResourceAsStream("/var/forms.jsonl")) {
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

    private static double z(double c) {
        return Distributions.normal(0, 1).quantile(c);
    }

    @Test
    void studentTAgainstScipy() {
        int checked = 0;
        for (Map<String, Object> r : rows("tvar")) {
            double c = num(r.get("c"));
            double nu = num(r.get("nu"));
            double mu = num(r.get("mu"));
            double sg = num(r.get("sg"));
            near(num(r.get("var")), ParametricForms.studentTVar(mu, sg, nu, c), 1e-11, "var " + nu + "@" + c);
            near(num(r.get("es")), ParametricForms.studentTExpectedShortfall(mu, sg, nu, c), 1e-9, "es " + nu + "@" + c);
            checked++;
        }
        assertEquals(16, checked);
    }

    @Test
    void studentTTendsToNormalAndHasHeavierTails() {
        assertEquals(z(0.999), ParametricForms.studentTVar(0, 1, 1e7, 0.999), 1e-5);
        double normalEs = Distributions.normal(0, 1).pdf(z(0.99)) / 0.01;
        assertTrue(ParametricForms.studentTExpectedShortfall(0, 1, 5, 0.99) > normalEs);
        assertThrows(MathException.class, () -> ParametricForms.studentTVar(0, 1, 2, 0.99));
    }

    @Test
    void cornishFisherAgainstTheFormula() {
        int checked = 0;
        for (Map<String, Object> r : rows("cf")) {
            double c = num(r.get("c"));
            double s = num(r.get("S"));
            double k = num(r.get("K"));
            if (num(r.get("ok")) == 1) {
                near(num(r.get("var")), ParametricForms.cornishFisherVar(0, 1, s, k, c), 1e-13, "cf " + s + "," + k + "@" + c);
            } else {
                assertThrows(MathException.class, () -> ParametricForms.cornishFisherVar(0, 1, s, k, c));
            }
            checked++;
        }
        assertEquals(16, checked);
        assertEquals(-5 + 2 * z(0.99), ParametricForms.cornishFisherVar(5, 2, 0, 0, 0.99), 1e-15);
    }

    @Test
    void portfolioAndComponents() {
        Mat cov = Mat.ofRows(new double[] {4, 1, 0.5}, new double[] {1, 9, -2}, new double[] {0.5, -2, 16});
        Vec w = Vec.of(10, -5, 3);
        double var = ParametricForms.normalPortfolioVar(w, cov, 0.99);
        double[] comp = ParametricForms.componentNormalVar(w, cov, 0.99);
        double s = comp[0] + comp[1] + comp[2];
        assertEquals(var, s, 1e-12 * var);
        // by hand: w' cov w = 400 + 225 + 144 + 2 (10)(-5)(1) + 2 (10)(3)(0.5) + 2 (-5)(3)(-2) = 769 - 100 + 30 + 60 = 759
        assertEquals(z(0.99) * Math.sqrt(759), var, 1e-8);
    }

    @Test
    void refusals() {
        assertThrows(MathException.class, () -> ParametricForms.studentTVar(0, -1, 5, 0.99));
        assertThrows(MathException.class, () -> ParametricForms.studentTVar(Double.NaN, 1, 5, 0.99));
        assertThrows(MathException.class, () -> ParametricForms.normalPortfolioVar(Vec.of(1), Mat.ofRows(new double[] {1}), 1));
    }
}
