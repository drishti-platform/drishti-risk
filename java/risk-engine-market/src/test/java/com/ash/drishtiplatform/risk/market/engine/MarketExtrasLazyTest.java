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
package com.ash.drishtiplatform.risk.market.engine;

import static org.assertj.core.api.Assertions.assertThat;

import com.ash.drishtiplatform.api.engine.Answer;
import com.ash.drishtiplatform.api.engine.host.HostControl;
import com.ash.drishtiplatform.api.engine.tck.Cases;
import com.ash.drishtiplatform.api.engine.tck.KitHost;
import com.ash.drishtiplatform.api.engine.tck.RachanaEl;
import java.nio.file.Path;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * The extra inputs of the market-risk engine are read at the first output that needs them, one at a time, and the session's memory is
 * what it holds (i9b P2): a session asked {@code period-stats} reads {@code var-history} and nothing else; one asked {@code backtest}
 * reads {@code var-history} and {@code desk-pnl}; {@code memoryBytes()} follows the heap the kept rows really take.
 */
class MarketExtrasLazyTest {

    static final int DESK_ROWS = 40_000;

    @TempDir
    Path work;

    @Test
    void aSessionReadsOnlyTheInputsItsOutputNeeds() throws Exception {
        KitHost host = new KitHost(KitHost.of(MarketRiskEngine.class), work, new RachanaEl());
        Cases.Case c = given(host, 50);
        try (KitHost.Opened o = host.open(c, KitHost.Variation.PLAIN)) {
            MarketSession s = (MarketSession) o.session();
            assertThat(s.day().extras().loaded()).as("nothing is read when the session opens").isEmpty();
            ask(host, o, c, "period-stats", o.control());
            assertThat(s.day().extras().loaded()).as("period-stats reads var-history only").containsExactly(MarketExtras.HISTORY);
            ask(host, o, c, "backtest", o.control());
            assertThat(s.day().extras().loaded()).containsExactlyInAnyOrder(MarketExtras.HISTORY, MarketExtras.DESK_PNL);
        }
    }

    @Test
    void memoryBytesFollowsTheHeapTheKeptRowsTake() throws Exception {
        KitHost host = new KitHost(KitHost.of(MarketRiskEngine.class), work, new RachanaEl());
        Cases.Case c = given(host, DESK_ROWS);
        try (KitHost.Opened o = host.open(c, KitHost.Variation.PLAIN)) {
            MarketSession s = (MarketSession) o.session();
            long before = used();
            long beforeBytes = s.memoryBytes();
            ask(host, o, c, "backtest", o.control());
            long measured = used() - before;
            long counted = s.memoryBytes() - beforeBytes;
            long old = 256L * DESK_ROWS;
            System.out.printf("desk-pnl %,d rows: measured heap %,d bytes; memoryBytes now %,d (the earlier flat count %,d)%n", DESK_ROWS,
                    measured, counted, old);
            assertThat(counted).as("the ledger is within 20% of the measured heap").isBetween((long) (measured * 0.8), (long) (measured * 1.2));
        }
    }

    private static long used() {
        for (int i = 0; i < 5; i++) {
            System.gc();
        }
        Runtime r = Runtime.getRuntime();
        return r.totalMemory() - r.freeMemory();
    }

    static Answer ask(KitHost host, KitHost.Opened o, Cases.Case c, String output, HostControl control) throws Exception {
        Map<String, Object> params = output.equals("backtest") ? Map.of("node", "") : Map.of("node", "", "period", "", "measure", "var");
        Cases.Case asked = new Cases.Case(c.suite(), c.engine(), null, c.id(), c.source(), false, c.given(),
                new Cases.Ask(List.of(output), params, "all", 0), c.expect(), null, List.of(), c.laws(), null);
        var r = KitHost.request(host.descriptor(), asked, KitHost.Variation.PLAIN);
        return host.within(() -> o.session().ask(r, control));
    }

    static Cases.Case given(KitHost host, int deskRows) {
        List<Map<String, Object>> history = new ArrayList<>();
        for (int i = 0; i < 4; i++) {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("BUSINESS_DATE", LocalDate.parse("2026-01-07").plusDays(i).toString());
            m.put("HIERARCHY", "MGMT");
            m.put("NODE_ID", "MGMT~A");
            m.put("NODE_NAME", "Desk A");
            m.put("PARENT_ID", "MGMT~BANK");
            m.put("LEVEL", "desk");
            m.put("RESULT_VERSION", 1);
            m.put("CAPTURE_ID", "CAP-" + i);
            m.put("VAR", 5 + i);
            m.put("ES", 6);
            m.put("CONFIDENCE", 0.99);
            m.put("SVAR", 8);
            m.put("SES", 10);
            m.put("HYPO_PNL", -1);
            m.put("BACKTEST_CONFIDENCE", 0.975);
            m.put("BACKTEST_VAR", 4);
            m.put("SYNTHETIC", false);
            m.put("CURRENCY", "USD");
            history.add(m);
        }
        List<Map<String, Object>> desk = new ArrayList<>(deskRows);
        for (int i = 0; i < deskRows; i++) {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("DESK_PNL_ID", new StringBuilder("DP-").append(i));   // not Strings: the session's own copies are what is measured
            m.put("BUSINESS_DATE", LocalDate.parse("2025-01-01").plusDays(i % 360));
            m.put("DESK_ID", new StringBuilder("D").append(i % 50));
            m.put("LEGAL_ENTITY", new StringBuilder("LE-").append(i % 7));
            m.put("ACTUAL_PNL", (i % 101) - 50.0);
            m.put("HYPOTHETICAL_PNL", (i % 97) - 48.0);
            desk.add(m);
        }
        Map<String, List<Map<String, Object>>> rows = new TreeMap<>();
        host.descriptor().inputs().keySet().forEach(i -> rows.put(i, null));
        rows.put("var-history", history);
        rows.put("desk-pnl", desk);
        Map<String, Object> options = new LinkedHashMap<>();
        options.put("hierarchies", List.of(Map.of("id", "MGMT", "title", "Management", "levels", "DESK", "level-names", "desk", "ids", "leaf",
                "root-id", "BANK", "root-name", "Bank")));
        return new Cases.Case("market-risk/extras-lazy", "market-risk", null, "extras-lazy-" + deskRows, "a unit test", false,
                new Cases.Given(Map.of("date", "2026-01-13"), options, rows, Map.of(), Map.of()),
                new Cases.Ask(List.of("period-stats"), Map.of(), "all", 0), Map.of("status", "complete"), null, List.of(),
                new Cases.Laws(null, Set.of(), null), null);
    }
}
