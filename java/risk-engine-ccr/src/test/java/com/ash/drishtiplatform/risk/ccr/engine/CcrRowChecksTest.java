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
import com.ash.drishtiplatform.api.engine.EngineException;
import com.ash.drishtiplatform.api.engine.Table;
import com.ash.drishtiplatform.api.engine.tck.EngineHarness;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;
import org.junit.jupiter.api.Test;

/**
 * A path row the engine cannot use refuses the date (RSK-3105) and says which trade, what it has and what is needed: never a bare exception,
 * never a figure made from it. The run has three grid points (0 to 2) and two paths.
 */
class CcrRowChecksTest {

    private static final String RUN = "the run XR-2 of 2026-01-13 has a row the engine cannot use: the trade T2 (netting set NS-1)";

    /** T1 and T2 in NS-1 on three grid points; {@code change} is applied to T2's row at {@code point}. */
    static EngineHarness date(int point, Consumer<Map<String, Object>> change) {
        double[][][] mtm = {{{40, -20}, {60, 10}, {30, -10}}, {{-10, 30}, {0, -20}, {20, 0}}};
        List<Map<String, Object>> rows = new ArrayList<>();
        for (int t = 0; t < 2; t++) {
            for (int g = 0; g < 3; g++) {
                Map<String, Object> m = new HashMap<>(Map.of("TRADE_ID", "T" + (t + 1), "GRID_INDEX", g, "NETTING_SET", "NS-1", "COUNTERPARTY", "CP-1",
                        "LEGAL_ENTITY", "LE-1", "MATURITY_DATE", "2028-06-30", "NOTIONAL", 100, "MTM", List.of(mtm[t][g][0], mtm[t][g][1])));
                if (t == 1 && g == point) {
                    change.accept(m);
                }
                rows.add(m);
                if (m.remove("ONLY") != null) {                         // T2 keeps this row alone
                    rows.removeIf(x -> x != m && x.get("TRADE_ID").equals("T2"));
                }
            }
        }
        return EngineHarness.of(CcrEngine.class).snapshot("date", "2026-01-13")
                .rows("simulation-run", List.of(Map.of("RUN_ID", "XR-2", "BATCH_ID", "B1", "BUSINESS_DATE", "2026-01-13", "PATHS", 2,
                        "GRID_DATES", "2026-04-14,2026-07-14,2028-01-13", "GRID_ROLE", "PRIMARY,PRIMARY,PRIMARY", "LOOKBACK_OF", "-1,-1,-1")))
                .rows("exposure-path", rows)
                .rows("netting-set", List.of(Map.of("NETTING_SET_ID", "NS-1", "COUNTERPARTY", "CP-1", "LEGAL_ENTITY", "LE-1")));
    }

    static String ask(EngineHarness h) {
        try (EngineHarness.Opened s = h.open()) {
            Answer a = s.ask(List.of("exposure-profile"), Map.of("scope", "BANK"));
            Table t = a.table("exposure-profile");
            StringBuilder b = new StringBuilder("answered:");
            for (int r = 0; r < t.rows(); r++) {
                b.append(' ').append(t.value("EE", r));
            }
            a.notes().stream().filter(n -> !n.startsWith("answered without ") && !n.startsWith("FAILED_TRADES 0:")).forEach(n -> b.append(" [").append(n).append(']'));
            return b.toString();
        } catch (EngineException e) {
            return e.code() + " " + e.getMessage();
        } catch (Exception e) {
            return e.toString();
        }
    }

    private static void refused(String answer, String why) {
        assertThat(answer).startsWith("RSK-3105").contains(RUN).contains(why);
    }

    @Test
    void cleanRowsAnswerTheSumsByHand() {
        // NS-1: (30, 10), (60, -10), (50, -10)
        assertThat(ask(date(0, m -> { }))).isEqualTo("answered: 20.0 30.0 25.0");
    }

    @Test
    void aVectorShorterThanTheRunsPathsIsRefused() {
        refused(ask(date(1, m -> m.put("MTM", List.of(0.0)))), "its vector at grid index 1 holds 1 values and the run's PATHS needs 2");
    }

    @Test
    void aVectorLongerThanTheRunsPathsIsRefusedNotCut() {
        refused(ask(date(1, m -> m.put("MTM", List.of(0.0, -20.0, 500.0)))), "its vector at grid index 1 holds 3 values and the run's PATHS needs 2");
    }

    @Test
    void aValueThatIsNotANumberIsRefused() {
        refused(ask(date(1, m -> m.put("MTM", Arrays.asList(0.0, Double.NaN)))), "its vector at grid index 1 holds NaN at path 1 and every path needs a finite number");
        refused(ask(date(1, m -> m.put("MTM", List.of(Double.POSITIVE_INFINITY, 0.0)))), "holds Infinity at path 0");
    }

    @Test
    void aMissingGridIndexIsRefusedNotAddedToTheFirstPoint() {
        String why = "a row has no GRID_INDEX and the run's grid needs one of 0 to 2";
        refused(ask(date(0, m -> m.remove("GRID_INDEX"))), why);
        EngineHarness alone = date(2, m -> {
            m.remove("GRID_INDEX");
            m.put("ONLY", true);
        });
        refused(ask(alone), why);                                       // T2's one row is of the last point: added to the first, EE 30 35 15 for 20 35 25
    }

    @Test
    void aGridIndexOffTheGridOrBetweenPointsIsRefused() {
        refused(ask(date(2, m -> m.put("GRID_INDEX", 3))), "a row has GRID_INDEX 3 and the run's grid needs one of 0 to 2");
        refused(ask(date(0, m -> m.put("GRID_INDEX", -1))), "a row has GRID_INDEX -1 and the run's grid needs one of 0 to 2");
        refused(ask(date(1, m -> m.put("GRID_INDEX", 1.5))), "a row has GRID_INDEX 1.5 and the run's grid needs one of 0 to 2");
    }

    @Test
    void aRowWithoutItsVectorOrItsTradeIsRefused() {
        // without T2's row at the second point: EE 20 35 25 for 20 30 25
        refused(ask(date(1, m -> m.remove("MTM"))), "its row at grid index 1 has no vector (MTM) and the run's PATHS needs 2 values, or the STATUS failed");
        assertThat(ask(date(1, m -> m.remove("TRADE_ID")))).startsWith("RSK-3105").contains("a row has no TRADE_ID and every row needs one");
    }

    @Test
    void aFailedRowTakesItsWholeTradeOutCounted() {
        Consumer<Map<String, Object>> failed = m -> {
            m.remove("MTM");
            m.put("STATUS", "failed");
        };
        // T1 alone: (40, -20), (60, 10), (30, -10); with T2 at two of its three points it would read 20 35 25
        String counted = "answered: 20.0 35.0 15.0 [FAILED_TRADES 1: trades of the run XR-2 whose simulator says they failed (STATUS failed); they are in no figure]";
        assertThat(ask(date(1, failed))).isEqualTo(counted);
        assertThat(ask(date(1, failed).option("vector-tier", "mapped"))).isEqualTo(counted);
    }

    @Test
    void everyAnswerSaysTheCountNoneToo() throws Exception {
        for (int failed : new int[] {0, 1}) {
            try (EngineHarness.Opened s = date(1, m -> {
                if (failed == 1) {
                    m.remove("MTM");
                    m.put("STATUS", "failed");
                }
            }).open()) {
                for (int i = 0; i < 2; i++) {
                    assertThat(s.ask(List.of("exposure-profile"), Map.of("scope", "BANK")).notes()).filteredOn(n -> n.startsWith("FAILED_TRADES "))
                            .singleElement().asString().startsWith("FAILED_TRADES " + failed + ": trades of the run XR-2");
                }
            }
        }
    }
}
