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
import com.ash.drishtiplatform.api.engine.EngineException;
import com.ash.drishtiplatform.api.engine.tck.EngineHarness;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;
import org.junit.jupiter.api.Test;

/**
 * A vector row the engine cannot use refuses the date (ENG-3006) and names the row, the trade, what it has and what is needed: the bank's VaR
 * is never answered without the trade, nor with a value of another currency taken as USD. A row its pricer says failed is left out, counted.
 * T1 is in USD, T2 in EUR; four scenarios, so VaR is minus the worst.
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
            Answer a = s.ask(List.of("headline"), Map.of("scenario-set", "", "window", 0, "currency", "USD"));
            List<String> notes = a.notes().stream().filter(n -> !n.startsWith("FAILED_TRADES 0:") && !n.startsWith("ROWS_LEFT_OUT 0:")).toList();
            return "VaR " + a.table("headline").value("VAR", 0) + (notes.isEmpty() ? "" : " " + notes);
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
    void aCurrencyWithoutARateOnTheSetIsLeftOutCountedAndNamed() {
        // without the trade the bank's VaR reads 10 for 30, and says so
        assertThat(ask(date(m -> { }, fx("GBP", FLAT)))).startsWith("VaR 10.0 [ROWS_LEFT_OUT 1: rows of the scenario set HS-4 that cannot be used; they are in no figure: ")
                .contains("PV-T2", "the trade T2 is in EUR and the scenario set HS-4 has no rates for it (fx-scenario)");
    }

    @Test
    void aCurrencyWhoseRatesCannotBeUsedSaysWhy() {
        assertThat(ask(date(m -> { }, fx("EUR", List.of(1.25, 1.25))))).startsWith("VaR 10.0 [ROWS_LEFT_OUT 1: rows of the scenario set HS-4 that cannot be used; they are in no figure: ")
                .contains("the trade T2 is in EUR and the scenario set HS-4 has no rates for it", "EUR: 2 scenario rates; the scenario set has 4");
    }

    @Test
    void aRowWithoutACurrencyIsLeftOut() {
        assertThat(ask(date(m -> m.remove("CURRENCY"), fx("EUR", FLAT)))).startsWith("VaR 10.0 [ROWS_LEFT_OUT 1: rows of the scenario set HS-4 that cannot be used; they are in no figure: ").contains("the trade T2 has no CURRENCY");
    }

    /** One rule for a row that cannot be used: left out of every figure, counted and named with its reason; the rest answered. */
    private static void refused(Consumer<Map<String, Object>> t2, String why) {
        assertThat(ask(date(t2, fx("EUR", FLAT)))).startsWith("VaR 10.0 [ROWS_LEFT_OUT 1: rows of the scenario set HS-4 that cannot be used; they are in no figure: ").contains(why).endsWith("]");
    }

    @Test
    void aDateNoneOfWhoseRowsCanBeUsedIsRefused() {
        assertThat(ask(date(m -> { }, fx("GBP", FLAT)).rows("scenario-pv", List.of(pv("T2", "EUR", List.of(84.0, 110.0, 100.0, 100.0))))))
                .startsWith("ENG-3006").contains("none of its rows can be used, 1 left out, the first: PV-T2: the trade T2 is in EUR");
    }

    @Test
    void aValueThatIsNotANumberRefusesTheDate() {
        // summed with the others it would read 2 for 30
        refused(m -> m.put("SCENARIO_PV", List.of(Double.NaN, 110.0, 100.0, 100.0)),
                "PV-T2: the trade T2 has NaN under the scenario 2026-01-07 of the set HS-4 and every scenario needs a finite number");
        refused(m -> m.put("SCENARIO_PV", List.of(84.0, 110.0, Double.NEGATIVE_INFINITY, 100.0)), "has -Infinity under the scenario 2026-01-09");
    }

    @Test
    void aRowWithoutItsVectorRefusesTheDate() {
        // without the trade: 10 for 30
        refused(m -> m.remove("SCENARIO_PV"), "PV-T2: the trade T2 has no scenario PVs (SCENARIO_PV) and the scenario set HS-4 needs 4");
        refused(m -> m.put("STATUS", "failed"), "PV-T2: the trade T2 has the STATUS failed and 4 scenario PVs: a failed row carries none");
    }

    @Test
    void aRowWithoutItsIdsRefusesTheDate() {
        // without the trade: 10 for 30
        refused(m -> m.remove("SCENARIO_PV_ID"), "a row of scenario-pv: the trade T2 has no SCENARIO_PV_ID and every row needs one");
        refused(m -> m.remove("SCENARIO_SET_ID"), "PV-T2: the trade T2 has no SCENARIO_SET_ID and its scenario PVs need one (the date's set is HS-4)");
        refused(m -> m.remove("TRADE_ID"), "PV-T2: the trade null has no TRADE_ID and no POSITION_ID");
    }

    /**
     * The rule both routes share (VAR_GUIDE.md section 8.4, VarRows): a currency not written as its code, a blank scenario set and a bad value
     * before the VaR window leave the row out here, as the host's own loader leaves it out; only supplied scenario FX converts a row.
     */
    @Test
    void theRuleBothRoutesShareLeavesTheseRowsOut() {
        refused(m -> m.put("CURRENCY", "eur"), "the trade T2 has the CURRENCY 'eur' and a currency is its code in capital letters with no spaces");
        refused(m -> m.put("CURRENCY", " EUR"), "the trade T2 has the CURRENCY ' EUR' and a currency is its code in capital letters with no spaces");
        refused(m -> m.put("SCENARIO_SET_ID", " "), "the trade T2 has no SCENARIO_SET_ID and its scenario PVs need one (the date's set is HS-4)");
        // a window of the newest 2 scenarios: a NaN under the first scenario is outside it and still leaves the row out (T1 alone: VaR 2)
        try (EngineHarness.Opened s = date(m -> m.put("SCENARIO_PV", List.of(Double.NaN, 110.0, 100.0, 100.0)), fx("EUR", FLAT)).open()) {
            Answer a = s.ask(List.of("headline"), Map.of("scenario-set", "", "window", 2, "currency", "USD"));
            assertThat(a.table("headline").value("VAR", 0)).isEqualTo(2.0);
            assertThat(a.notes()).anySatisfy(n -> assertThat(n).startsWith("ROWS_LEFT_OUT 1:").contains("the trade T2 has NaN under the scenario 2026-01-07"));
        } catch (Exception e) {
            throw new AssertionError(e);
        }
    }

    @Test
    void aMissingBasePvAndAnotherLengthAreNamed() {
        refused(m -> m.remove("BASE_PV"), "PV-T2: the trade T2 has no BASE_PV and its scenario PVs need a finite one to give a P&L");
        refused(m -> m.put("SCENARIO_PV", List.of(84.0, 110.0, 100.0, 100.0, 100.0)), "the trade T2 has 5 scenario PVs and the scenario set HS-4 needs 4");
        refused(m -> m.put("SCENARIO_PV", List.of(84.0, 110.0, 100.0)), "the trade T2 has 3 scenario PVs and the scenario set HS-4 needs 4");
    }

    @Test
    void aFailedRowIsLeftOutAndCountedACancelOnlyLeftOut() {
        Consumer<Map<String, Object>> failed = m -> {
            m.remove("SCENARIO_PV");
            m.put("STATUS", "failed");
        };
        String counted = "VaR 10.0 [FAILED_TRADES 1: trades of the scenario set HS-4 whose pricer says they failed (STATUS failed, no vector); they are in no figure]";
        assertThat(ask(date(failed, fx("EUR", FLAT)))).isEqualTo(counted);
        assertThat(ask(date(failed, fx("EUR", FLAT)).option("vector-tier", "mapped"))).isEqualTo(counted);
        assertThat(ask(date(m -> {
            m.remove("SCENARIO_PV");
            m.put("TRADE_STATUS", "CANCELLED");
        }, fx("EUR", FLAT)))).isEqualTo("VaR 10.0");
    }

    @Test
    void everyAnswerSaysTheCountNoneToo() throws Exception {
        // the same ask again is answered from what the session keeps: the count is said with it, so a missing note means not counted
        for (int failed : new int[] {0, 1}) {
            try (EngineHarness.Opened s = date(m -> {
                if (failed == 1) {
                    m.remove("SCENARIO_PV");
                    m.put("STATUS", "failed");
                }
            }, fx("EUR", FLAT)).open()) {
                for (int i = 0; i < 2; i++) {
                    assertThat(s.ask(List.of("headline"), Map.of("scenario-set", "", "window", 0, "currency", "USD")).notes())
                            .filteredOn(n -> n.startsWith("FAILED_TRADES ")).singleElement().asString()
                            .startsWith("FAILED_TRADES " + failed + ": trades of the scenario set HS-4");
                }
            }
        }
    }

    // ------------------------------------------------------------------------------------------------- P&L vectors in their CURRENCY

    private static EngineHarness pnl(String currency, List<Map<String, Object>> fx) {
        List<Map<String, Object>> rows = new ArrayList<>();
        Map.of("T1", List.of(-10.0, 5.0, 3.0, -2.0), "T2", List.of(-16.0, 10.0, 0.0, 0.0)).forEach((trade, v) -> {
            Map<String, Object> m = new HashMap<>(Map.of("VECTOR_ID", "PNL-" + trade, "SCENARIO_SET_ID", "HS-4", "TRADE_ID", trade, "TRADE_STATUS", "NEW",
                    "CURRENCY", "USD", "DESK", "A", "TT_BOOK", "A1", "PV", 100.0, "PNL", v));
            if (trade.equals("T2")) {
                m.put("CURRENCY", currency);
            }
            rows.add(m);
        });
        return date(m -> { }, fx).rows("scenario-pv", List.of()).rows("pnl-vector", rows);
    }

    @Test
    void aPnlVectorIsConvertedAtEachScenariosRate() {
        // the figures of the host's own loader (VarIntake) on the same rows; taken as USD, every one of them would read 26
        assertThat(ask(pnl("USD", fx("EUR", FLAT)))).isEqualTo("VaR 26.0");
        assertThat(ask(pnl("EUR", fx("EUR", FLAT)))).isEqualTo("VaR 30.0");
        assertThat(ask(pnl("EUR", fx("EUR", List.of(1.5, 1.25, 1.25, 1.25))))).isEqualTo("VaR 34.0");
    }

    @Test
    void aPnlVectorWhoseCurrencyHasNoRatesIsLeftOut() {
        assertThat(ask(pnl("EUR", fx("GBP", FLAT)))).startsWith("VaR 10.0 [ROWS_LEFT_OUT 1: rows of the scenario set HS-4 that cannot be used; they are in no figure: ")
                .contains("PNL-T2: the trade T2 is in EUR and the scenario set HS-4 has no rates for it (fx-scenario)");
    }
}
