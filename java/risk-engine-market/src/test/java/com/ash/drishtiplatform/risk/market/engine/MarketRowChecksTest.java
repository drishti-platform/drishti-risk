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

import com.ash.drishtiplatform.api.engine.EngineException;
import com.ash.drishtiplatform.api.engine.Table;
import com.ash.drishtiplatform.api.engine.tck.EngineHarness;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;
import org.junit.jupiter.api.Test;

/**
 * A scenario-PV row the engine cannot turn into USD refuses the date (ENG-3006) and names the trade, its currency and the scenario set: the
 * bank's VaR is never answered without the trade. T1 is in USD, T2 in EUR; four scenarios, so VaR is minus the worst.
 */
class MarketRowChecksTest {

    private static Map<String, Object> pv(String trade, String currency, List<Double> pvs) {
        return new HashMap<>(Map.of("SCENARIO_PV_ID", "PV-" + trade, "SCENARIO_SET_ID", "HS-4", "TRADE_ID", trade, "TRADE_STATUS", "NEW", "CURRENCY", currency,
                "DESK", "A", "TT_BOOK", "A1", "BASE_PV", 100.0, "SCENARIO_PV", pvs));
    }

    static EngineHarness date(Consumer<Map<String, Object>> t2, List<Map<String, Object>> fx) {
        Map<String, Object> second = pv("T2", "EUR", List.of(84.0, 110.0, 100.0, 100.0));
        t2.accept(second);
        return EngineHarness.of(MarketRiskEngine.class).snapshot("date", "2026-01-13")
                .option("hierarchies", List.of(Map.of("id", "MGMT", "title", "Management", "levels", "DESK", "level-names", "desk", "ids", "leaf", "root-id", "BANK",
                        "root-name", "Bank")))
                .rows("scenario-set", List.of(Map.of("SCENARIO_SET_ID", "HS-4", "SET_TYPE", "HISTORICAL", "SCENARIO_DATES",
                        "2026-01-07,2026-01-08,2026-01-09,2026-01-12")))
                .rows("fx-scenario", fx)
                .rows("scenario-pv", new ArrayList<>(List.of(pv("T1", "USD", List.of(90.0, 105.0, 103.0, 98.0)), second)));
    }

    static List<Map<String, Object>> fx(String currency, List<Double> rates) {
        return List.of(Map.of("FX_SCENARIO_ID", "FX-" + currency, "SCENARIO_SET_ID", "HS-4", "CURRENCY", currency, "RATE", 1.25, "RATES", rates));
    }

    static final List<Double> FLAT = List.of(1.25, 1.25, 1.25, 1.25);

    static String ask(EngineHarness h) {
        try (EngineHarness.Opened s = h.open()) {
            Table t = s.ask(List.of("headline"), Map.of("scenario-set", "", "window", 0, "currency", "USD")).table("headline");
            return "VaR " + t.value("VAR", 0);
        } catch (EngineException e) {
            return e.code() + " " + e.getMessage();
        } catch (Exception e) {
            return e.toString();
        }
    }

    @Test
    void theRightFigureHoldsBothTrades() {
        // T1: -10, 5, 3, -2; T2 in USD: -20, 12.5, 0, 0; the worst of the sums is -30
        assertThat(ask(date(m -> { }, fx("EUR", FLAT)))).isEqualTo("VaR 30.0");
    }

    @Test
    void aCurrencyWithoutARateOnTheSetRefusesTheDate() {
        // without the trade the bank's VaR would read 10 for 30
        assertThat(ask(date(m -> { }, fx("GBP", FLAT)))).startsWith("ENG-3006")
                .contains("PV-T2", "the trade T2 is in EUR and the scenario set HS-4 has no rates for it (fx-scenario)");
    }

    @Test
    void aCurrencyWhoseRatesCannotBeUsedSaysWhy() {
        assertThat(ask(date(m -> { }, fx("EUR", List.of(1.25, 1.25))))).startsWith("ENG-3006")
                .contains("the trade T2 is in EUR and the scenario set HS-4 has no rates for it", "EUR: 2 scenario rates; the scenario set has 4");
    }

    @Test
    void aRowWithoutACurrencyRefusesTheDate() {
        assertThat(ask(date(m -> m.remove("CURRENCY"), fx("EUR", FLAT)))).startsWith("ENG-3006").contains("the trade T2 has no CURRENCY");
    }
}
