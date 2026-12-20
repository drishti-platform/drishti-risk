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
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.ash.drishtiplatform.api.engine.EngineException;
import com.ash.drishtiplatform.api.engine.tck.Cases;
import com.ash.drishtiplatform.api.engine.tck.KitHost;
import com.ash.drishtiplatform.api.engine.tck.RachanaEl;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * The exposure path rows are reserved on the host's budget while they are read, 4,096 rows a batch: a file too large for the budget ends in
 * ENG-5002 before it is all read, and everything reserved is given back; a file that fits holds its reservation once (the book's own does not count the rows again).
 */
class CcrLargeFileReservationTest {

    @TempDir
    Path work;

    private static Cases.Case given(KitHost host, int rows) {
        List<Map<String, Object>> paths = new ArrayList<>(rows);
        for (int i = 0; i < rows; i++) {
            Map<String, Object> m = new HashMap<>();
            m.put("TRADE_ID", "T" + (i / 3));
            m.put("GRID_INDEX", i % 3);
            m.put("NETTING_SET", "NS-1");
            m.put("COUNTERPARTY", "CP-1");
            m.put("LEGAL_ENTITY", "LE-1");
            m.put("DESK", "D1");
            m.put("TT_BOOK", "B1");
            m.put("ASSET_CLASS", "IR");
            m.put("PRODUCT", "SWAP");
            m.put("MATURITY_DATE", "2028-06-30");
            m.put("NOTIONAL", 100);
            m.put("MTM", List.of(1.0, 2.0));
            paths.add(m);
        }
        Map<String, List<Map<String, Object>>> all = new TreeMap<>();
        host.descriptor().inputs().keySet().forEach(i -> all.put(i, null));
        all.put("simulation-run", List.of(Map.of("RUN_ID", "XR-2", "BATCH_ID", "B1", "BUSINESS_DATE", "2026-01-13", "PATHS", 2,
                "GRID_DATES", "2026-04-14,2026-07-14,2028-01-13", "GRID_ROLE", "PRIMARY,PRIMARY,PRIMARY", "LOOKBACK_OF", "-1,-1,-1")));
        all.put("exposure-path", paths);
        all.put("netting-set", List.of(Map.of("NETTING_SET_ID", "NS-1", "COUNTERPARTY", "CP-1", "LEGAL_ENTITY", "LE-1")));
        return new Cases.Case("ccr/large-file", "ccr", null, "large-file-" + rows, "a unit test", false,
                new Cases.Given(Map.of("date", "2026-01-13"), Map.of("vector-tier", "heap"), all, Map.of(), Map.of()),
                new Cases.Ask(List.of("netting-set-summary"), Map.of(), "all", 0), Map.of("status", "complete"), null, List.of(),
                new Cases.Laws(null, Set.of(), null), null);
    }

    private static com.ash.drishtiplatform.api.engine.Answer ask(KitHost host, KitHost.Opened o, Cases.Case c) throws Exception {
        var r = KitHost.request(host.descriptor(), c, KitHost.Variation.PLAIN);
        return host.within(() -> o.session().ask(r, o.control()));
    }

    @Test
    void aFileTooLargeForTheBudgetIsRefusedBeforeItIsAllReadAndEverythingIsGivenBack() throws Exception {
        int rows = 60_000;
        KitHost host = new KitHost(KitHost.of(CcrEngine.class), work, new RachanaEl());
        Cases.Case c = given(host, rows);
        try (KitHost.Opened o = host.open(c, KitHost.Variation.PLAIN.budget(6L << 20))) {
            var budget = o.context().budget();
            assertThatThrownBy(() -> ask(host, o, c)).isInstanceOfSatisfying(EngineException.class, e -> assertThat(e.code()).isEqualTo("ENG-5002"));
            assertThat(budget.used()).as("everything reserved while reading is given back").isZero();
            assertThat(budget.peak()).as("refused part-way: the batches read so far, not the whole file").isLessThanOrEqualTo(6L << 20);
            assertThat(budget.refusals()).isPositive();
        }
    }

    @Test
    void aFileThatFitsHoldsItsRowsOnceAndGivesThemBackWhenTheSessionEnds() throws Exception {
        KitHost host = new KitHost(KitHost.of(CcrEngine.class), work.resolve("fits"), new RachanaEl());
        Cases.Case c = given(host, 9_000);
        try (KitHost.Opened o = host.open(c, KitHost.Variation.PLAIN.budget(256L << 20))) {
            var budget = o.context().budget();
            assertThat(ask(host, o, c).table("netting-set-summary").rows()).isEqualTo(1);
            assertThat(budget.refusals()).isZero();
            assertThat(budget.used()).isPositive();
            o.session().close();
            assertThat(budget.used()).isZero();
        }
    }
}
