/*
 * Drishti Risk · risk engines by contract.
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
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/**
 * Heap gate i9c: on the mapped tier the session lets go of the exposure path rows when its last ask ends and reads them again at the next
 * ask; the answers are the same, and the session's weight falls below the weight of a session that keeps the rows (the heap tier).
 */
class CcrPathRowsReleaseTest {

    private static List<Map<String, Object>> paths() {
        double[][][] mtm = {{{40, -20}, {60, 10}, {30, -10}}, {{-10, 30}, {0, -20}, {20, 0}}, {{5, 15}, {-5, 25}, {10, 10}}};
        List<Map<String, Object>> rows = new ArrayList<>();
        for (int t = 0; t < 3; t++) {
            for (int g = 0; g < 3; g++) {
                Map<String, Object> m = new HashMap<>();
                m.put("TRADE_ID", "T" + (t + 1));
                m.put("GRID_INDEX", g);
                m.put("NETTING_SET", t < 2 ? "NS-1" : "NS-2");
                m.put("COUNTERPARTY", t < 2 ? "CP-1" : "CP-2");
                m.put("LEGAL_ENTITY", t < 2 ? "LE-1" : "LE-2");
                m.put("DESK", "D1");
                m.put("TT_BOOK", "B1");
                m.put("ASSET_CLASS", "IR");
                m.put("PRODUCT", "SWAP");
                m.put("MATURITY_DATE", "2028-06-30");
                m.put("NOTIONAL", 100);
                m.put("MTM", List.of(mtm[t][g][0], mtm[t][g][1]));
                rows.add(m);
            }
        }
        return rows;
    }

    private static EngineHarness harness(String tier) {
        return EngineHarness.of(CcrEngine.class).snapshot("date", "2026-01-13").option("vector-tier", tier)
                .rows("simulation-run", List.of(Map.of("RUN_ID", "XR-2", "BATCH_ID", "B1", "BUSINESS_DATE", "2026-01-13", "PATHS", 2,
                        "GRID_DATES", "2026-04-14,2026-07-14,2028-01-13", "GRID_ROLE", "PRIMARY,PRIMARY,PRIMARY", "LOOKBACK_OF", "-1,-1,-1")))
                .rows("exposure-path", paths())
                .rows("netting-set", List.of(Map.of("NETTING_SET_ID", "NS-1", "COUNTERPARTY", "CP-1", "LEGAL_ENTITY", "LE-1"),
                        Map.of("NETTING_SET_ID", "NS-2", "COUNTERPARTY", "CP-2", "LEGAL_ENTITY", "LE-2")));
    }

    private static final Map<String, Object> PARAMS = Map.of();

    /** Every cell of the table, as text (lists as their elements). */
    private static List<String> cells(com.ash.drishtiplatform.api.engine.Table t) {
        List<String> out = new ArrayList<>();
        for (var col : t.schema().columns()) {
            for (int r = 0; r < t.rows(); r++) {
                Object v = t.value(col.name(), r);
                out.add(v instanceof double[] d ? java.util.Arrays.toString(d) : String.valueOf(v));
            }
        }
        return out;
    }

    @Test
    void theMappedTierReleasesThePathRowsAfterTheLastAskAndReadsThemAgain() throws Exception {
        long keptWeight;
        List<String> kept;
        try (EngineHarness.Opened s = harness("heap").open()) {
            Answer a = s.ask(List.of("netting-set-summary"), PARAMS);
            assertThat(a.table("netting-set-summary").rows()).isEqualTo(2);
            kept = cells(a.table("netting-set-summary"));
            keptWeight = s.memoryBytes();
        }
        try (EngineHarness.Opened s = harness("mapped").open()) {
            Answer first = s.ask(List.of("netting-set-summary"), PARAMS);
            long after = s.memoryBytes();
            Answer second = s.ask(List.of("netting-set-summary"), PARAMS);          // the rows are read again: same answer
            assertThat(cells(first.table("netting-set-summary"))).isEqualTo(kept);
            assertThat(cells(second.table("netting-set-summary"))).isEqualTo(kept);
            assertThat(after).as("the path rows are not held once the ask ended").isLessThan(keptWeight);
            assertThat(s.memoryBytes()).as("nor after the second").isEqualTo(after);
        }
    }
}
