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
import com.ash.drishtiplatform.api.engine.Descriptor;
import com.ash.drishtiplatform.api.engine.Table;
import com.ash.drishtiplatform.api.engine.tck.Cases;
import com.ash.drishtiplatform.api.engine.tck.KitHost;
import com.ash.drishtiplatform.api.engine.tck.RachanaEl;
import java.nio.file.Path;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.stream.Collectors;
import java.util.stream.IntStream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

/**
 * The scenario window cuts the normal set only: a stress set is the stress period itself and is used whole, as Drishti's own route does
 * (VAR_GUIDE.md section 18.8), whether it is longer than the window, as long or shorter. T1 (desk A) loses 500 and T2 (desk B) 300 on the
 * oldest day of each set, far more than on any other day: a set that lost its oldest day shows at once.
 */
class MarketStressWindowTest {

    private static final int WINDOW = 12;
    private static final int NORMAL_DAYS = 20;

    @TempDir
    Path work;

    private static List<Double> pnl(int days, double oldest, int seed) {
        Random r = new Random(seed);
        List<Double> v = new ArrayList<>(List.of(oldest));
        IntStream.range(1, days).forEach(i -> v.add((double) (r.nextInt(81) - 40)));
        return v;
    }

    private static Map<String, Object> row(String trade, String desk, String set, List<Double> pnl) {
        return Map.of("VECTOR_ID", trade + set, "SCENARIO_SET_ID", set, "TRADE_ID", trade, "TRADE_STATUS", "NEW", "CURRENCY", "USD", "DESK", desk, "TT_BOOK",
                desk + "1", "PV", 100.0, "PNL", pnl);
    }

    private static Map<String, Object> set(String id, String type, LocalDate first, int days) {
        return Map.of("SCENARIO_SET_ID", id, "SET_TYPE", type, "SCENARIO_DATES",
                IntStream.range(0, days).mapToObj(i -> first.plusDays(i).toString()).collect(Collectors.joining(",")));
    }

    private static Map<String, Object> fx(String set, int days) {
        return Map.of("FX_SCENARIO_ID", "FX-" + set, "SCENARIO_SET_ID", set, "CURRENCY", "EUR", "RATE", 1.25, "RATES", java.util.Collections.nCopies(days, 1.25));
    }

    private Cases.Case date(KitHost kit, String tier, int stressDays, String output, Map<String, Object> params) {
        Map<String, List<Map<String, Object>>> rows = new TreeMap<>();
        kit.descriptor().inputs().keySet().forEach(i -> rows.put(i, null));
        rows.put("pnl-vector", List.of(row("T1", "A", "HS-N", pnl(NORMAL_DAYS, -500, 1)), row("T2", "B", "HS-N", pnl(NORMAL_DAYS, -300, 2)),
                row("T1", "A", "HS-STRESS-X", pnl(stressDays, -500, 3)), row("T2", "B", "HS-STRESS-X", pnl(stressDays, -300, 4))));
        rows.put("scenario-set", List.of(set("HS-N", "HISTORICAL", LocalDate.of(2025, 12, 1), NORMAL_DAYS),
                set("HS-STRESS-X", "STRESS", LocalDate.of(2008, 9, 1), stressDays)));
        rows.put("fx-scenario", List.of(fx("HS-N", NORMAL_DAYS), fx("HS-STRESS-X", stressDays)));
        Map<String, Object> options = Map.of("vector-tier", tier, "hierarchies", List.of(Map.of("id", "MGMT", "title", "Management", "levels", "DESK",
                "level-names", "desk", "ids", "leaf", "root-id", "BANK", "root-name", "Bank")));
        return new Cases.Case("harness", "market-risk", null, "stress-window", "by hand", false,
                new Cases.Given(Map.of("date", "2026-01-13"), options, rows, Map.of(), Map.of()), new Cases.Ask(List.of(output), params, "all", 0),
                Map.of("status", "complete"), null, List.of(), new Cases.Laws(null, java.util.Set.of(), null), null);
    }

    /** One output's whole table as text, every column of every row. */
    private static String text(Table t) {
        StringBuilder b = new StringBuilder();
        t.schema().columns().forEach(c -> {
            b.append(c.name()).append(':');
            for (int i = 0; i < t.rows(); i++) {
                Object v = t.isNull(c.name(), i) ? null : t.value(c.name(), i);
                b.append(v instanceof double[] d ? java.util.Arrays.toString(d) : v).append(' ');
            }
            b.append('\n');
        });
        return b.toString();
    }

    private Table ask(KitHost kit, String tier, int stressDays, String output, Map<String, Object> params) throws Exception {
        Cases.Case c = date(kit, tier, stressDays, output, params);
        KitHost.Variation v = KitHost.Variation.PLAIN.threads(2).budget(256L << 20).images(true);
        try (KitHost.Opened o = kit.open(c, v)) {
            Answer a = kit.within(() -> o.session().ask(KitHost.request(kit.descriptor(), c, v), o.control()));
            assertThat(a.table(output)).as(output + " " + params + ": " + a.missing()).isNotNull();
            return a.table(output);
        }
    }

    private KitHost kit() {
        return new KitHost(KitHost.of(MarketRiskEngine.class), work, new RachanaEl());
    }

    private static Map<String, Object> params(int window, boolean stressed, String horizon, String method) {
        Map<String, Object> m = new HashMap<>(Map.of("scenario-set", "", "window", window, "currency", "USD", "stressed", stressed, "horizon", horizon,
                "ten-day-method", method, "rows", List.of(0, 1), "node", "MGMT~BANK", "parts", List.of(0, -1, 1, -1)));
        m.put("bins", 4);
        return m;
    }

    /** Every output that reads the stress set says the same with the window and without it: 1-day, 10-day both ways, heap and mapped. */
    @ParameterizedTest
    @CsvSource({"16, heap", "12, heap", "10, heap", "16, mapped", "16, mapped-double", "12, mapped", "12, mapped-double", "10, mapped", "10, mapped-double"})
    void everyStressedOutputUsesTheStressSetWhole(int stressDays, String tier) throws Exception {
        KitHost kit = kit();
        TreeSet<String> asked = new TreeSet<>();
        Map<String, String> cut = new TreeMap<>();
        for (Map.Entry<String, Descriptor.Output> e : kit.descriptor().outputs().entrySet()) {
            if (!e.getValue().params().contains("stressed")) {
                continue;
            }
            asked.add(e.getKey());
            for (String[] h : new String[][] {{"1d", "sqrt10"}, {"10d", "sqrt10"}, {"10d", "sum"}}) {
                Map<String, Object> whole = params(0, true, h[0], h[1]);
                Map<String, Object> windowed = params(WINDOW, true, h[0], h[1]);
                whole.keySet().retainAll(e.getValue().params());
                windowed.keySet().retainAll(e.getValue().params());
                String want = text(ask(kit, tier, stressDays, e.getKey(), whole));
                if (!want.equals(text(ask(kit, tier, stressDays, e.getKey(), windowed)))) {
                    cut.put(e.getKey() + " " + String.join(" ", h), "differs with window " + WINDOW);
                }
            }
        }
        assertThat(asked).contains("node-var-horizon", "node-pvar", "scope-var", "scope-path", "scope-backtest", "scope-contributions", "scope-pcomponents",
                "scope-pmatrix", "scope-pvar", "scope-scenarios");
        assertThat(cut).as("stress set of " + stressDays + " days, " + tier).isEmpty();
    }

    /** By hand: the bank's worst stressed day is the set's oldest, 500 + 300; its ES at 97.5 % is that day too; the 10-day figure √10 times it. */
    @Test
    void theOldestStressDayIsInTheFigures() throws Exception {
        for (int days : new int[] {16, 12, 10}) {
            Table t = ask(kit(), "heap", days, "scope-var", keep(params(WINDOW, true, "1d", "sqrt10")));
            assertThat(t.value("VAR", 0)).as("VaR, " + days + " days").isEqualTo(800.0);
            assertThat(t.value("ES", 0)).as("ES, " + days + " days").isEqualTo(800.0);
            assertThat((Double) ask(kit(), "heap", days, "scope-var", keep(params(WINDOW, true, "10d", "sqrt10"))).value("VAR", 0)).as("10-day, " + days + " days")
                    .isEqualTo(800.0 * Math.sqrt(10));
        }
    }

    /** The normal set is cut as before: its oldest day, the same loss of 800, is out of the newest twelve. */
    @Test
    void theNormalSetIsStillCutToTheWindow() throws Exception {
        assertThat(ask(kit(), "heap", 16, "scope-var", keep(params(0, false, "1d", "sqrt10"))).value("VAR", 0)).isEqualTo(800.0);
        assertThat((Double) ask(kit(), "heap", 16, "scope-var", keep(params(WINDOW, false, "1d", "sqrt10"))).value("VAR", 0)).isLessThan(81.0);
    }

    private static Map<String, Object> keep(Map<String, Object> params) {
        params.keySet().removeAll(List.of("parts", "bins"));
        return params;
    }
}
