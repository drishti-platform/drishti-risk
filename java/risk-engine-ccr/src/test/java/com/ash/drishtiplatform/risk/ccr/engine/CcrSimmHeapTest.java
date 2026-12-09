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
package com.ash.drishtiplatform.risk.ccr.engine;

import static org.assertj.core.api.Assertions.assertThat;

import com.ash.drishtiplatform.api.engine.Answer;
import com.ash.drishtiplatform.api.engine.tck.EngineHarness;
import java.lang.management.ManagementFactory;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;
import org.junit.jupiter.api.Test;

/**
 * The SIMM heap of a session at 10,000 trades (i9a E2, I9A_ANALYSIS.md section 4, "SIMM heap"): 10,000 trades in 500 netting sets, 12
 * sensitivity elements a trade (120,000 rows). Measures the heap the session's SIMM inputs take once read (the columnar elements) against
 * the boxed layout they replaced (a map a row, a fresh text a cell, as the input rows were held before), and the session's own count.
 * Small on purpose (the local cap of 10,000 trades); the numbers are printed for the lane's report.
 */
class CcrSimmHeapTest {

    static final int TRADES = 10_000;
    static final int SETS = 500;
    static final int ELEMENTS = 12;
    static final String[][] FACTORS = {
        {"IR/CURVE/USD/OIS/1Y", "InterestRate", "CURVE", "1", "USD", "1y", "OIS", "DV01"},
        {"IR/CURVE/USD/OIS/5Y", "InterestRate", "CURVE", "1", "USD", "5y", "OIS", "DV01"},
        {"IR/CURVE/USD/OIS/10Y", "InterestRate", "CURVE", "1", "USD", "10y", "OIS", "DV01"},
        {"IR/CURVE/EUR/OIS/2Y", "InterestRate", "CURVE", "1", "EUR", "2y", "OIS", "DV01"},
        {"FX/SPOT/EUR", "FX", "SPOT", "1", "EUR", null, null, "DELTA"}};

    @Test
    void theSimmInputsOfTenThousandTradesAreHeldByColumn() throws Exception {
        List<Map<String, Object>> rows = elements();
        Map<String, Object> toy = new com.fasterxml.jackson.databind.ObjectMapper().readValue(
                Files.readString(Path.of(System.getProperty("risk.repo.root", "../.."), "tck", "harvested", "ccr", "simm-toy.jsonl")).lines().findFirst().orElseThrow(), Map.class);
        List<Map<String, Object>> factors = new ArrayList<>();
        for (String[] f : FACTORS) {
            Map<String, Object> m = new HashMap<>();
            m.put("RISK_FACTOR", f[0]);
            m.put("SIMM_RISK_CLASS", f[1]);
            m.put("FACTOR_TYPE", f[2]);
            m.put("SIMM_BUCKET", f[3]);
            m.put("QUALIFIER", f[4]);
            if (f[5] != null) {
                m.put("SIMM_LABEL1", f[5]);
                m.put("SIMM_LABEL2", f[6]);
            }
            factors.add(m);
        }

        long before = used();
        List<Map<String, Object>> boxed = boxed(rows);
        long boxedBytes = used() - before;
        assertThat(boxed).hasSize(rows.size());
        boxed = null;

        try (EngineHarness.Opened s = EngineHarness.of(CcrEngine.class).snapshot("date", "2026-07-08").rows("sensitivity-element", rows)
                .rows("risk-factor", factors).rows("simm-parameters", List.of(Map.of("VERSION", toy.get("VERSION"), "TEXT", toy.get("TEXT")))).open()) {
            long open = used();
            long t0 = System.nanoTime();
            Answer a = s.ask(List.of("simm-total"), Map.of("simm-version", "TOY-1"));
            long firstMs = (System.nanoTime() - t0) / 1_000_000;
            assertThat(a.table("simm-total").rows()).isEqualTo(SETS);
            a = null;
            long held = used() - open;
            long counted = s.memoryBytes();
            t0 = System.nanoTime();
            s.ask(List.of("simm-total"), Map.of("simm-version", "TOY-1", "simm-scope", "NSET:NS-00007"));
            long warmMs = (System.nanoTime() - t0) / 1_000_000;
            System.out.printf("SIMM heap at %,d trades (%,d elements): boxed rows %,d bytes; columnar session %,d bytes measured, %,d counted;"
                    + " first ask (every set) %d ms, a set after it %d ms%n", TRADES, rows.size(), boxedBytes, held, counted, firstMs, warmMs);
            assertThat(held).as("the columnar elements take less heap than the boxed rows did").isLessThan(boxedBytes);
            assertThat(counted).as("the session counts its SIMM inputs").isGreaterThan(rows.size() * 8L);
        }
    }

    /** The elements, deterministic: trade t in set t mod 500, 12 elements of the five factors, values from a seeded generator. */
    static List<Map<String, Object>> elements() {
        Random r = new Random(7);
        List<Map<String, Object>> out = new ArrayList<>(TRADES * ELEMENTS);
        for (int t = 0; t < TRADES; t++) {
            String trade = String.format("TR-%06d", t);
            String set = String.format("NS-%05d", t % SETS);
            for (int e = 0; e < ELEMENTS; e++) {
                String[] f = FACTORS[e % FACTORS.length];
                Map<String, Object> m = new HashMap<>();
                m.put("SENSITIVITY_ID", "S-" + trade);
                m.put("ELEMENT", (double) (e + 1));
                m.put("TRADE_ID", trade);
                m.put("NETTING_SET", set);
                m.put("COUNTERPARTY", "CP-" + set.substring(3));
                m.put("LEGAL_ENTITY", "LE-" + (t % 3));
                m.put("DESK", "DESK-" + (t % 7));
                m.put("TT_BOOK", "BOOK-" + (t % 31));
                m.put("PRODUCT_GROUP", f[1].equals("FX") ? "FX" : "Rates");
                m.put("RISK_FACTOR", f[0]);
                m.put("MEASURE", f[7]);
                m.put("VALUE", Math.round((r.nextDouble() - 0.5) * 20_000));
                m.put("CURRENCY", "USD");
                out.add(m);
            }
        }
        return out;
    }

    /** The layout the inputs had before: a map a row, every cell a fresh object as a batch decodes it (a text, a boxed double). */
    static List<Map<String, Object>> boxed(List<Map<String, Object>> rows) {
        List<Map<String, Object>> out = new ArrayList<>(rows.size());
        for (Map<String, Object> r : rows) {
            Map<String, Object> m = new HashMap<>();
            r.forEach((k, v) -> m.put(k, v instanceof Number n ? (Object) Double.valueOf(n.doubleValue()) : new String(v.toString())));
            out.add(m);
        }
        return out;
    }

    static long used() {
        for (int i = 0; i < 4; i++) {
            System.gc();
        }
        return ManagementFactory.getMemoryMXBean().getHeapMemoryUsage().getUsed();
    }
}
