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
import com.ash.drishtiplatform.api.engine.Descriptors;
import com.ash.drishtiplatform.api.engine.Engine;
import com.ash.drishtiplatform.api.engine.EngineException;
import com.ash.drishtiplatform.api.engine.InputTable;
import com.ash.drishtiplatform.api.engine.Inputs;
import com.ash.drishtiplatform.api.engine.Session;
import com.ash.drishtiplatform.api.engine.host.ImageFile;
import com.ash.drishtiplatform.api.engine.tck.Cases;
import com.ash.drishtiplatform.api.engine.tck.KitHost;
import com.ash.drishtiplatform.api.engine.tck.RachanaEl;
import java.io.InputStream;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Proxy;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.function.Consumer;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * A date whose rows are not one run the engine can answer is refused by a code of its own (RSK-3170 to RSK-3175), so that the host answers
 * it by its own route; a date of one run is answered as ever. T1 and T2 in USD over four scenarios: T1 is -10, 5, 3, -2 and T2 is
 * -20, 12, 0, 0, so the VaR of both is 30, of T1 alone 10, and a morning VaR of 30 is wrong once T2 is cancelled.
 */
class MarketUnanswerableDateTest {

    private static final String DATE = "2026-01-13";
    private static final Map<String, Object> PARAMS = Map.of("scenario-set", "", "window", 0, "currency", "USD");

    @TempDir
    Path work;

    // ------------------------------------------------------------------------------------------------------------------ the rows

    private static Map<String, Object> row(String input, String trade, List<Double> pnl) {
        Map<String, Object> m = new HashMap<>(Map.of("SCENARIO_SET_ID", "HS-4", "TRADE_ID", trade, "TRADE_STATUS", "NEW", "CURRENCY", "USD", "DESK", "A",
                "TT_BOOK", "A1", "RUN_KIND", "FULL", "BATCH_ID", "B-1"));
        m.putAll(Map.of("GRAIN", "TRADE", "SOURCE_SYSTEM", "MUREX"));
        if (input.equals("pnl-vector")) {
            m.putAll(Map.of("VECTOR_ID", "V-" + trade, "VALUE_TYPE", "PNL", "PV", 100.0, "PNL", pnl));
        } else {
            m.putAll(Map.of("SCENARIO_PV_ID", "V-" + trade, "VALUE_TYPE", "PV", "BASE_PV", 100.0, "SCENARIO_PV", pnl.stream().map(x -> 100 + x).toList(),
                    "VALUATION_DATE", DATE, "BASE_VALUATION_DATE", DATE));
        }
        return m;
    }

    private static Map<String, Object> with(Map<String, Object> row, Object... changes) {
        for (int i = 0; i < changes.length; i += 2) {
            if (changes[i + 1] == null) {
                row.remove(String.valueOf(changes[i]));
            } else {
                row.put(String.valueOf(changes[i]), changes[i + 1]);
            }
        }
        return row;
    }

    private static Map<String, Object> t1(String input) {
        return row(input, "T1", List.of(-10.0, 5.0, 3.0, -2.0));
    }

    private static Map<String, Object> t2(String input) {
        return row(input, "T2", List.of(-20.0, 12.0, 0.0, 0.0));
    }

    /** The cancel of T2 a pricing system sends during the day: no vector. */
    private static Map<String, Object> cancel(String input) {
        return with(t2(input), key(input), "V-T2-I-1", "RUN_KIND", "INTRADAY", "BATCH_ID", "I-1", "TRADE_STATUS", "CANCELLED",
                input.equals("pnl-vector") ? "PNL" : "SCENARIO_PV", null);
    }

    private static String key(String input) {
        return input.equals("pnl-vector") ? "VECTOR_ID" : "SCENARIO_PV_ID";
    }

    /** A supplied position that names its trades. */
    private static Map<String, Object> position(String input, String id, String trades) {
        return with(t1(input), key(input), "V-" + id, "TRADE_ID", null, "POSITION_ID", id, "GRAIN", "POSITION", "SOURCE_SYSTEM", "ENDUR", "TRADE_IDS", trades);
    }

    // ------------------------------------------------------------------------------------------------------------------ the host

    private record Host(KitHost kit) {

        Cases.Case date(Map<String, List<Map<String, Object>>> vectors, String tier, Object visibility) {
            Map<String, List<Map<String, Object>>> rows = new TreeMap<>();
            kit.descriptor().inputs().keySet().forEach(i -> rows.put(i, null));
            rows.put("scenario-set", List.of(Map.of("SCENARIO_SET_ID", "HS-4", "SET_TYPE", "HISTORICAL", "SCENARIO_DATES", "2026-01-07,2026-01-08,2026-01-09,2026-01-12"),
                    Map.of("SCENARIO_SET_ID", "ST-2", "SET_TYPE", "STRESS", "SCENARIO_DATES", "2008-10-09,2008-10-10")));
            rows.put("fx-scenario", List.of(Map.of("FX_SCENARIO_ID", "FX-EUR", "SCENARIO_SET_ID", "HS-4", "CURRENCY", "EUR", "RATE", 1.25, "RATES",
                    List.of(1.25, 1.25, 1.25, 1.25))));
            rows.putAll(vectors);
            Map<String, Object> options = Map.of("vector-tier", tier, "hierarchies", List.of(Map.of("id", "MGMT", "title", "Management", "levels", "DESK",
                    "level-names", "desk", "ids", "leaf", "root-id", "BANK", "root-name", "Bank")));
            return new Cases.Case("harness", "market-risk", null, "one-run", "by hand", false,
                    new Cases.Given(Map.of("date", DATE), options, rows, Map.of(), Map.of()), new Cases.Ask(List.of("headline"), PARAMS, visibility, 0),
                    Map.of("status", "complete"), null, List.of(), new Cases.Laws(null, java.util.Set.of(), null), null);
        }
    }

    private Host host() {
        return host(KitHost.of(MarketRiskEngine.class));
    }

    private Host host(KitHost.Subject subject) {
        return new Host(new KitHost(subject, work, new RachanaEl()));
    }

    private static KitHost.Variation variation() {
        return KitHost.Variation.PLAIN.threads(2).budget(256L << 20).images(true);
    }

    private static String said(java.util.concurrent.Callable<Answer> ask) {
        return said("headline", ask);
    }

    /** {@code answered} when the answer holds the table; else the refusal. */
    private static String answered(String table, java.util.concurrent.Callable<Answer> ask) throws Exception {
        try {
            Answer a = ask.call();
            return a.table(table) == null ? "missing " + a.missing() : "answered";
        } catch (EngineException e) {
            return e.code() + " " + e.getMessage();
        }
    }

    private static String said(String table, java.util.concurrent.Callable<Answer> ask) {
        try {
            return "VaR " + ask.call().table(table).value("VAR", 0);
        } catch (EngineException e) {
            return e.code() + " " + e.kind() + " " + e.getMessage();
        } catch (Exception e) {
            return e.toString();
        }
    }

    private static Map<String, List<Map<String, Object>>> of(String input, List<Map<String, Object>> rows) {
        return Map.of(input, rows);
    }

    /** What the engine says of the date: its VaR, or its refusal; the same on both tiers. */
    private String ask(Map<String, List<Map<String, Object>>> vectors) throws Exception {
        String heap = ask(vectors, "heap", "all");
        assertThat(ask(vectors, "mapped", "all")).as("the mapped tier says what the heap tier says").isEqualTo(heap);
        return heap;
    }

    private String ask(Map<String, List<Map<String, Object>>> vectors, String tier, Object visibility) throws Exception {
        Host h = host();
        try (KitHost.Opened o = h.kit().open(h.date(vectors, tier, visibility), variation())) {
            return said(() -> h.kit().within(() -> o.session().ask(o.request(visibility, 0), o.control())));
        }
    }

    private void refused(String code, String words, Map<String, List<Map<String, Object>>> vectors) throws Exception {
        assertThat(ask(vectors)).isEqualTo(code + " REFUSED " + words);
    }

    // ------------------------------------------------------------------------------------------------------------------ one run

    @Test
    void aDateOfOneRunIsAnswered() throws Exception {
        for (String in : List.of("pnl-vector", "scenario-pv")) {
            assertThat(ask(of(in, List.of(t1(in), t2(in))))).isEqualTo("VaR 30.0");
        }
    }

    @Test
    void tableWithoutTheColumnsAnswersAsBefore() throws Exception {
        for (String in : List.of("pnl-vector", "scenario-pv")) {
            List<Map<String, Object>> rows = List.of(t1(in), t2(in));
            for (String c : List.of("RUN_KIND", "BATCH_ID", "VALUE_TYPE", "GRAIN", "SOURCE_SYSTEM", "VALUATION_DATE", "BASE_VALUATION_DATE")) {
                rows.forEach(r -> r.remove(c));
                assertThat(ask(of(in, rows))).as("without " + c + " and those before it").isEqualTo("VaR 30.0");
            }
        }
    }

    /** A table loaded before its sender or its loader knew the columns: they are there, and nobody fills them (null, or blank). */
    @Test
    void columnsThatNoRowFillsAnswerAsBefore() throws Exception {
        for (String in : List.of("pnl-vector", "scenario-pv")) {
            for (Object nothing : new Object[] {" ", ""}) {
                List<Map<String, Object>> rows = List.of(t1(in), t2(in));
                for (String c : List.of("RUN_KIND", "BATCH_ID", "VALUE_TYPE", "GRAIN", "SOURCE_SYSTEM", "TRADE_IDS", "VALUATION_DATE", "BASE_VALUATION_DATE")) {
                    rows.forEach(r -> r.put(c, nothing));
                    assertThat(ask(of(in, rows))).as("nobody fills " + c + " nor those before it").isEqualTo("VaR 30.0");
                }
            }
        }
        // one input from an older sender beside one that says everything: each is judged by its own rows
        Map<String, Object> old = with(t1("scenario-pv"), "VALUE_TYPE", " ", "GRAIN", " ", "SOURCE_SYSTEM", " ");
        assertThat(ask(Map.of("scenario-pv", List.of(old), "pnl-vector", List.of(t2("pnl-vector"))))).isEqualTo("VaR 30.0");
    }

    /** Two senders in one input, one of them without the fields: a blank contradicts nothing, and both senders' trades are counted. */
    @Test
    void blankRecordFieldIsNeverARefusal() throws Exception {
        for (String in : List.of("pnl-vector", "scenario-pv")) {
            List<String> fields = List.of("VALUE_TYPE", "GRAIN", "SOURCE_SYSTEM", "RUN_KIND", "BATCH_ID", "TRADE_IDS", "VALUATION_DATE", "BASE_VALUATION_DATE");
            for (Object nothing : new Object[] {" ", null}) {
                Map<String, Object> all = t2(in);
                for (String c : fields) {
                    assertThat(ask(of(in, List.of(t1(in), with(t2(in), c, nothing))))).as(in + ": T2 without " + c).isEqualTo("VaR 30.0");
                    with(all, c, nothing);
                }
                assertThat(ask(of(in, List.of(t1(in), all)))).as(in + ": T2 says nothing of itself").isEqualTo("VaR 30.0");
            }
        }
    }

    @Test
    void blankRowBesideAContradictionIsStillRefused() throws Exception {
        for (String in : List.of("pnl-vector", "scenario-pv")) {
            refused("RSK-3174", "V-T1: GRAIN BOOK is not TRADE or POSITION", of(in, List.of(with(t1(in), "GRAIN", "BOOK"), with(t2(in), "GRAIN", " "))));
            refused("RSK-3170", DATE + " has intraday updates (V-T2-I-1, batch I-1" + UPDATED,
                    of(in, List.of(with(t1(in), "RUN_KIND", " "), t2(in), with(cancel(in), "VALUE_TYPE", " ", "GRAIN", " ", "SOURCE_SYSTEM", " "))));
        }
    }

    /** The valuation date as the stores give it: a text, a timestamp's text, a day count; only a text that starts with a day is checked. */
    @Test
    void valuationDateInEveryFormIsAnswered() throws Exception {
        String in = "scenario-pv";
        for (Object day : new Object[] {DATE, DATE + "T00:00:00Z", DATE + " 00:00:00.0", DATE + "T00:00:00.000000-05:00", "20466", 20466.0, "20260113", "1768262400000000"}) {
            List<Map<String, Object>> rows = List.of(with(t1(in), "VALUATION_DATE", day, "BASE_VALUATION_DATE", day), with(t2(in), "VALUATION_DATE", day, "BASE_VALUATION_DATE", day));
            assertThat(ask(of(in, rows))).as("valued on " + day).isEqualTo("VaR 30.0");
        }
    }

    // ------------------------------------------------------------------------------------------------------------------ RSK-3170

    private static final String UPDATED = "): this engine answers the morning run alone and does not apply updates";

    @Test
    void intradayRowRefusesTheDate_pnlVector() throws Exception {
        refused("RSK-3170", DATE + " has intraday updates (V-T2-I-1, batch I-1" + UPDATED, of("pnl-vector", List.of(t1("pnl-vector"), t2("pnl-vector"), cancel("pnl-vector"))));
    }

    @Test
    void intradayRowRefusesTheDate_scenarioPv() throws Exception {
        refused("RSK-3170", DATE + " has intraday updates (V-T2-I-1, batch I-1" + UPDATED,
                of("scenario-pv", List.of(t1("scenario-pv"), t2("scenario-pv"), cancel("scenario-pv"))));
    }

    @Test
    void intradayNewTradeRefusesTheDate_inAnyCase() throws Exception {
        String in = "pnl-vector";
        refused("RSK-3170", DATE + " has intraday updates (V-T2, batch B-1" + UPDATED, of(in, List.of(t1(in), with(t2(in), "RUN_KIND", "intraday"))));
    }

    @Test
    void intradayRowWinsOverTheDuplicate_eitherOrder() throws Exception {
        String in = "pnl-vector";
        Map<String, Object> amended = with(t2(in), "VECTOR_ID", "V-T2-I-1", "RUN_KIND", "INTRADAY", "BATCH_ID", "I-1");
        String says = DATE + " has intraday updates (V-T2-I-1, batch I-1" + UPDATED;
        refused("RSK-3170", says, of(in, List.of(t1(in), t2(in), amended)));
        refused("RSK-3170", says, of(in, List.of(amended, t2(in), t1(in))));
        refused("RSK-3170", says, Map.of("scenario-pv", List.of(t1("scenario-pv"), t1("scenario-pv"), with(t2("scenario-pv"), "BATCH_ID", "B-2")), in, List.of(amended)));
    }

    @Test
    void intradayRowOfAnotherSetRefusesTheDate() throws Exception {
        String in = "pnl-vector";
        refused("RSK-3170", DATE + " has intraday updates (V-T2-I-1, batch I-1" + UPDATED, of(in, List.of(t1(in), t2(in), with(cancel(in), "SCENARIO_SET_ID", "HS-OTHER"))));
    }

    @Test
    void rowRulesDoNotHideTheRefusal() throws Exception {
        String in = "pnl-vector";
        Object deskA = Map.of(in, Map.of("eq", List.of("DESK", "A")), "scenario-pv", Map.of("eq", List.of("DESK", "A")));
        Map<String, List<Map<String, Object>>> rows = of(in, List.of(t1(in), t2(in), with(cancel(in), "DESK", "B")));
        assertThat(ask(rows, "heap", deskA)).startsWith("RSK-3170 REFUSED");
        assertThat(ask(rows, "mapped", deskA)).startsWith("RSK-3170 REFUSED");
    }

    // ------------------------------------------------------------------------------------------------------------------ RSK-3171 to RSK-3175

    @Test
    void twoMorningRunsRefuseTheDate() throws Exception {
        for (String in : List.of("pnl-vector", "scenario-pv")) {
            refused("RSK-3171", "the vectors of " + DATE + " come from 2 runs (BATCH_ID B-1, B-2): one run per date",
                    of(in, List.of(t1(in), with(t2(in), "BATCH_ID", "B-2"))));
        }
        refused("RSK-3171", "the vectors of " + DATE + " come from 2 runs (BATCH_ID B-1, B-2): one run per date",
                Map.of("scenario-pv", List.of(t1("scenario-pv")), "pnl-vector", List.of(with(t2("pnl-vector"), "BATCH_ID", "B-2", "SOURCE_SYSTEM", "ENDUR"))));
    }

    @Test
    void stressRunWithItsOwnBatchIsAnswered() throws Exception {
        String in = "pnl-vector";
        Map<String, Object> stress = with(row(in, "T2", List.of(-50.0, 1.0)), "VECTOR_ID", "V-T2-ST", "SCENARIO_SET_ID", "ST-2", "BATCH_ID", "S-1");
        assertThat(ask(of(in, List.of(t1(in), t2(in), stress)))).isEqualTo("VaR 30.0");
    }

    @Test
    void valuationDatesThatDifferRefuseTheDate() throws Exception {
        String in = "scenario-pv";
        refused("RSK-3172", "V-T2: the scenario PVs are valued on 2026-01-13 and the base PV on 2026-01-12: one run values both on one date",
                of(in, List.of(t1(in), with(t2(in), "VALUATION_DATE", DATE + "T18:00:00Z", "BASE_VALUATION_DATE", "2026-01-12"))));
        refused("RSK-3172", "V-T2: the PVs are valued on 2026-01-12, not on the business date 2026-01-13",
                of(in, List.of(t1(in), with(t2(in), "VALUATION_DATE", "2026-01-12", "BASE_VALUATION_DATE", "2026-01-12T01:00:00Z"))));
        assertThat(ask(of(in, List.of(t1(in), with(t2(in), "VALUATION_DATE", DATE + "T18:00:00Z"))))).isEqualTo("VaR 30.0");
    }

    @Test
    void positionCoveringATradeSentAloneRefusesTheDate() throws Exception {
        for (String in : List.of("pnl-vector", "scenario-pv")) {
            refused("RSK-3173", "the supplied position P9 covers the trade T2, which is also sent on its own: it would count twice",
                    of(in, List.of(t2(in), position(in, "P9", "[\"T8\",\"T2\"]"))));
            assertThat(ask(of(in, List.of(t2(in), position(in, "P9", "[\"T8\",\"T7\"]"))))).as("a position of other trades").isEqualTo("VaR 30.0");
        }
    }

    @Test
    void recordThatContradictsItselfRefusesTheDate() throws Exception {
        String in = "pnl-vector";
        refused("RSK-3174", "V-T2: VALUE_TYPE PV but the record is a P&L vector", of(in, List.of(t1(in), with(t2(in), "VALUE_TYPE", "PV"))));
        refused("RSK-3174", "V-T2: VALUE_TYPE PNL but the record is scenario PVs", of("scenario-pv", List.of(t1("scenario-pv"), with(t2("scenario-pv"), "VALUE_TYPE", "PNL"))));
        refused("RSK-3174", "V-T2: VALUE_TYPE SUM is not PV or PNL", of(in, List.of(t1(in), with(t2(in), "VALUE_TYPE", "SUM"))));
        refused("RSK-3174", "V-T2: GRAIN BOOK is not TRADE or POSITION", of(in, List.of(t1(in), with(t2(in), "GRAIN", "BOOK"))));
        refused("RSK-3174", "V-T2: GRAIN TRADE without a TRADE_ID", of(in, List.of(t1(in), with(t2(in), "TRADE_ID", null, "POSITION_ID", "P2"))));
        refused("RSK-3174", "V-T2: GRAIN TRADE with a POSITION_ID P2 (a trade's position is derived by the rules)",
                of(in, List.of(t1(in), with(t2(in), "POSITION_ID", "P2"))));
        refused("RSK-3174", "V-P9: GRAIN POSITION with a TRADE_ID T2 (a supplied position names its trades in TRADE_IDS)",
                of(in, List.of(t1(in), with(position(in, "P9", "[]"), "TRADE_ID", "T2"))));
        refused("RSK-3174", "V-P8: GRAIN POSITION without a POSITION_ID",
                of(in, List.of(position(in, "P9", "[]"), with(position(in, "P8", "[]"), "POSITION_ID", null))));
    }

    @Test
    void oneSystemTwoFormsRefusesTheDate() throws Exception {
        refused("RSK-3174", "MUREX sends PNL/TRADE and PV/TRADE on " + DATE + ": one source system sends one form and one grain on one date",
                Map.of("scenario-pv", List.of(t1("scenario-pv")), "pnl-vector", List.of(t2("pnl-vector"))));
        refused("RSK-3174", "MUREX sends PNL/POSITION and PNL/TRADE on " + DATE + ": one source system sends one form and one grain on one date",
                of("pnl-vector", List.of(t2("pnl-vector"), with(position("pnl-vector", "P9", "[]"), "SOURCE_SYSTEM", "MUREX"))));
    }

    @Test
    void aTradeSentTwiceRefusesTheDate() throws Exception {
        String in = "pnl-vector";
        refused("RSK-3175", "the vectors of " + DATE + " hold the trade T2 twice", of(in, List.of(t1(in), t2(in), with(t2(in), "VECTOR_ID", "V-T2-B"))));
    }

    /** The date is checked over every row whoever asks; a viewer of desk A is told the cause of a fault in desk B, and nothing of its rows. */
    @Test
    void aTradeTwiceOutsideTheViewersRowsRefusesTheDateWithoutNamingIt() throws Exception {
        String in = "pnl-vector";
        Object deskA = Map.of(in, Map.of("eq", List.of("DESK", "A")), "scenario-pv", Map.of("eq", List.of("DESK", "A")));
        Map<String, List<Map<String, Object>>> rows = of(in, List.of(with(t1(in), "DESK", "A"), with(t2(in), "DESK", "B"),
                with(t2(in), "VECTOR_ID", "V-T2-B", "DESK", "B")));
        for (String tier : List.of("heap", "mapped")) {
            assertThat(ask(rows, tier, deskA)).isEqualTo("RSK-3175 REFUSED no figure of " + DATE + ": a trade is sent twice");
            assertThat(ask(rows, tier, "all")).isEqualTo("RSK-3175 REFUSED the vectors of " + DATE + " hold the trade T2 twice");
        }
    }

    @Test
    void theRowNamedDoesNotDependOnTheOrderOfDelivery() throws Exception {
        String in = "pnl-vector";
        List<Map<String, Object>> rows = new ArrayList<>(List.of(with(t1(in), "GRAIN", "BOOK"), with(t2(in), "GRAIN", "SUM"), with(cancel(in), "RUN_KIND", "FULL", "GRAIN", "LOT",
                "BATCH_ID", "B-1")));
        refused("RSK-3174", "V-T1: GRAIN BOOK is not TRADE or POSITION", of(in, rows));
        java.util.Collections.reverse(rows);
        refused("RSK-3174", "V-T1: GRAIN BOOK is not TRADE or POSITION", of(in, rows));
    }

    // ------------------------------------------------------------------------------------------------------------------ the scenario sets

    private static Map<String, Object> set(String id, String type, String days, String own) {
        Map<String, Object> m = new HashMap<>(Map.of("SCENARIO_SET_ID", id, "SCENARIO_DATES", days));
        return with(m, "SET_TYPE", type, "BUSINESS_DATE", own);
    }

    private static final String DAYS = "2026-01-07,2026-01-08,2026-01-09,2026-01-12";
    private static final String CRISIS = "2008-10-07,2008-10-08,2008-10-09,2008-10-10";

    /** T1 and T2 on HS-4 and the date's sets given; {@code stress}: T1 alone also on that set, losing 50. */
    @SafeVarargs
    private static Map<String, List<Map<String, Object>>> sets(String stress, Map<String, Object>... sets) {
        String in = "pnl-vector";
        List<Map<String, Object>> rows = new ArrayList<>(List.of(t1(in), t2(in)));
        if (stress != null) {
            rows.add(with(row(in, "T1", List.of(-50.0, 1.0, 1.0, 1.0)), "VECTOR_ID", "V-T1-ST", "SCENARIO_SET_ID", stress, "BATCH_ID", "S-1"));
        }
        return Map.of(in, rows, "scenario-set", List.of(sets));
    }

    /** The VaR and, asked stressed, the stressed VaR; or the refusals. */
    private String stressed(Map<String, List<Map<String, Object>>> vectors) throws Exception {
        return over(vectors, "node-var-horizon", Map.of("scenario-set", "", "window", 0, "currency", "USD", "stressed", true));
    }

    /** The VaR of one table asked with these params; or the refusal. */
    private String over(Map<String, List<Map<String, Object>>> vectors, String table, Map<String, Object> params) throws Exception {
        Host h = host();
        Cases.Case c = h.date(vectors, "heap", "all");
        Cases.Case asked = new Cases.Case(c.suite(), c.engine(), null, c.id(), c.source(), false, c.given(), new Cases.Ask(List.of(table),
                params, "all", 0), c.expect(), null, List.of(), c.laws(), null);
        try (KitHost.Opened o = h.kit().open(asked, variation())) {
            return said(table, () -> h.kit().within(() -> o.session().ask(o.request("all", 0), o.control())));
        }
    }

    @Test
    void twoNormalSetsRefuseTheDate() throws Exception {
        refused("RSK-3176", DATE + " has two normal scenario sets (HS-4, HS-5): one per date",
                sets(null, set("HS-5", "HISTORICAL", DAYS, DATE), set("HS-4", "HISTORICAL", DAYS, DATE)));
    }

    @Test
    void twoStressSetsRefuseTheStressedFiguresAlone() throws Exception {
        Map<String, List<Map<String, Object>>> two = sets("ST-1", set("HS-4", "HISTORICAL", DAYS, DATE), set("ST-1", "STRESS", CRISIS, null),
                set("ST-2", "STRESS", CRISIS, null));
        assertThat(stressed(two)).isEqualTo("RSK-3176 REFUSED " + DATE + " has two stress scenario sets (ST-1, ST-2): one per date");
        assertThat(ask(two)).as("the date's one normal set answers").isEqualTo("VaR 30.0");
    }

    @Test
    void scenarioDaysOutOfOrderRefuseTheDate() throws Exception {
        refused("RSK-3177", "the scenario days of HS-4 are not in order at 2026-01-08",
                sets(null, set("HS-4", "HISTORICAL", "2026-01-07,2026-01-09,2026-01-08,2026-01-12", DATE)));
        refused("RSK-3177", "the scenario days of HS-4 are not in order at 2026-01-08",
                sets(null, set("HS-4", "HISTORICAL", "2026-01-07,2026-01-08,2026-01-08,2026-01-12", DATE)));
    }

    @Test
    void scenarioDayOnOrAfterTheDateIsAnsweredAsADayEarlier() throws Exception {
        String earlier = ask(sets(null, set("HS-4", "HISTORICAL", "2026-01-07,2026-01-08,2026-01-09,2026-01-12", DATE)));
        assertThat(earlier).isEqualTo("VaR 30.0");
        for (String last : List.of(DATE, "2026-01-14")) {
            assertThat(ask(sets(null, set("HS-4", "HISTORICAL", "2026-01-07,2026-01-08,2026-01-09," + last, DATE)))).as(last).isEqualTo(earlier);
        }
    }

    @Test
    void scenarioSetWithoutDaysRefusesTheDate() throws Exception {
        for (Object none : new Object[] {"", "[]", " "}) {
            refused("RSK-3177", "the scenario set HS-4 of " + DATE + " has no SCENARIO_DATES", sets(null, with(set("HS-4", "HISTORICAL", DAYS, DATE), "SCENARIO_DATES", none)));
        }
        Map<String, Object> absent = set("HS-4", "HISTORICAL", DAYS, DATE);
        absent.remove("SCENARIO_DATES");
        Host h = host();                                                // a table without the column: no figure, and the input named as missing
        try (KitHost.Opened o = h.kit().open(h.date(sets(null, absent), "heap", "all"), variation())) {
            assertThat(answered("headline", () -> h.kit().within(() -> o.session().ask(o.request("all", 0), o.control())))).startsWith("missing ")
                    .contains("scenario-set", "SCENARIO_DATES");
        }
    }

    @Test
    void earlierDatesSetIsIgnored() throws Exception {
        assertThat(ask(sets(null, set("HS-3", "HISTORICAL", DAYS, "2026-01-12"), set("HS-4", "HISTORICAL", DAYS, DATE)))).isEqualTo("VaR 30.0");
    }

    @Test
    void stressedSetTypeIsAStressSet() throws Exception {
        Map<String, List<Map<String, Object>>> vectors = sets("A-CRISIS", set("A-CRISIS", "STRESSED", CRISIS, null), set("HS-4", "HISTORICAL", DAYS, DATE));
        assertThat(ask(vectors)).isEqualTo("VaR 30.0");
        assertThat(stressed(vectors)).isEqualTo("VaR 50.0");
    }

    /** The scenario window is the normal set's: it leaves out HS-4's oldest day (the loss of 30), never the crisis's (the loss of 50). */
    @Test
    void theScenarioWindowNeverCutsTheStressSet() throws Exception {
        Map<String, List<Map<String, Object>>> vectors = sets("A-CRISIS", set("A-CRISIS", "STRESSED", CRISIS, null), set("HS-4", "HISTORICAL", DAYS, DATE));
        assertThat(over(vectors, "headline", Map.of("scenario-set", "", "window", 3, "currency", "USD"))).as("the normal set is cut").isEqualTo("VaR 2.0");
        for (int window : new int[] {0, 2, 3, 4, 250}) {
            assertThat(over(vectors, "node-var-horizon", Map.of("scenario-set", "", "window", window, "currency", "USD", "stressed", true)))
                    .as("stressed, window " + window).isEqualTo("VaR 50.0");
            assertThat(over(vectors, "headline", Map.of("scenario-set", "A-CRISIS", "window", window, "currency", "USD")))
                    .as("the stress set by its name, window " + window).isEqualTo("VaR 50.0");
        }
    }

    @Test
    void stressSetByItsPrefixIsNeverTheNormalSet() throws Exception {
        Map<String, List<Map<String, Object>>> vectors = sets("HS-STRESS-2008", set("HS-STRESS-2008", null, CRISIS, null), set("HT-4", null, DAYS, DATE));
        vectors.get("pnl-vector").subList(0, 2).forEach(r -> r.put("SCENARIO_SET_ID", "HT-4"));
        assertThat(ask(vectors)).isEqualTo("VaR 30.0");
        assertThat(stressed(vectors)).isEqualTo("VaR 50.0");
    }

    // ------------------------------------------------------------------------------------------------------------------ what is read

    /** The inputs of an opened session with every pass over a vector input written down ({@code scan pnl-vector}, {@code vectors pnl-vector}). */
    private static Inputs recorded(Inputs in, List<String> passes) {
        return (Inputs) Proxy.newProxyInstance(Inputs.class.getClassLoader(), new Class<?>[] {Inputs.class}, (p, m, a) -> {
            Object r = call(m, in, a);
            if (!(r instanceof InputTable t) || !List.of("pnl-vector", "scenario-pv").contains(t.name())) {
                return r;
            }
            return Proxy.newProxyInstance(InputTable.class.getClassLoader(), new Class<?>[] {InputTable.class}, (p2, m2, a2) -> {
                if (a2 != null && !m2.getName().equals("equals")) {
                    passes.add(m2.getName() + " " + t.name());
                }
                return call(m2, t, a2);
            });
        });
    }

    private static Object call(java.lang.reflect.Method m, Object on, Object[] args) throws Throwable {
        try {
            return m.invoke(on, args);
        } catch (InvocationTargetException e) {
            throw e.getCause();
        }
    }

    private void passes(List<Map<String, Object>> pnl, List<String> atOpen, List<String> first, List<String> second, String says) throws Exception {
        Host h = host();
        try (KitHost.Opened o = h.kit().open(h.date(of("pnl-vector", pnl), "heap", "all"), variation())) {
            List<String> passes = new ArrayList<>();
            Engine e = o.engine();
            Session s = h.kit().within(() -> e.session(o.session().snapshot(), recorded(inputs(o.session()), passes), o.control()));
            assertThat(passes).as("passes over the vector inputs when the session opens").isEqualTo(atOpen);
            assertThat(said(() -> h.kit().within(() -> s.ask(o.request("all", 0), o.control())))).startsWith(says);
            assertThat(passes).as("passes of the first ask").isEqualTo(first);
            passes.clear();
            assertThat(said(() -> h.kit().within(() -> s.ask(o.request("all", 0), o.control())))).startsWith(says);
            assertThat(passes).as("passes of the second ask").isEqualTo(second);
            s.close();
        }
    }

    private static Inputs inputs(Session s) throws Exception {
        java.lang.reflect.Field f = MarketDay.class.getDeclaredField("inputs");
        f.setAccessible(true);
        return (Inputs) f.get(((MarketSession) s).day());
    }

    @Test
    void sessionOpensWithoutReadingVectors_andAGoodDateIsReadOnce() throws Exception {
        String in = "pnl-vector";
        passes(List.of(t1(in), t2(in)), List.of(), List.of("scan pnl-vector", "vectors pnl-vector"), List.of(), "VaR 30.0");
    }

    @Test
    void refusalReadsNoVector_andSecondAskRefusesWithoutReading() throws Exception {
        String in = "pnl-vector";
        passes(List.of(t1(in), t2(in), cancel(in)), List.of(), List.of("scan pnl-vector"), List.of(), "RSK-3170 ");
    }

    /** Every output the descriptor says needs a vector input opens the book and is refused; scope-words reads no book and still answers. */
    @Test
    void everyOutputOfTheBookIsRefused_andScopeWordsIsNot() throws Exception {
        String in = "pnl-vector";
        Host h = host();
        Map<String, Object> all = Map.of("scenario-set", "", "window", 0, "rows", List.of(0), "parts", List.of(0), "nodes", List.of("MGMT~BANK"),
                "node", "MGMT~BANK", "scale", 2.0, "stressed", false);
        Cases.Case c = h.date(Map.of(in, List.of(t1(in), t2(in), cancel(in)), "system-basket",
                List.of(Map.of("PORTFOLIO_ID", "PB-1", "NAME", "All", "SCOPE", "DESK:A"))), "mapped", "all");
        Map<String, String> other = new TreeMap<>();
        int refused = 0;
        try (KitHost.Opened o = h.kit().open(c, variation())) {
            for (Map.Entry<String, Descriptor.Output> e : h.kit().descriptor().outputs().entrySet()) {
                boolean book = e.getValue().needsAny().contains(in);
                if (!book && !e.getKey().equals("scope-words")) {
                    continue;
                }
                Map<String, Object> params = new HashMap<>(all);
                params.keySet().retainAll(e.getValue().params());
                Cases.Case asked = new Cases.Case(c.suite(), c.engine(), null, c.id(), c.source(), false, c.given(), new Cases.Ask(List.of(e.getKey()), params, "all", 0),
                        c.expect(), null, List.of(), c.laws(), null);
                String says = answered(e.getKey(), () -> h.kit().within(() -> o.session().ask(KitHost.request(h.kit().descriptor(), asked, variation()), o.control())));
                if (book && says.startsWith("RSK-3170 ")) {
                    refused++;
                } else {
                    other.put(e.getKey(), says);
                }
            }
        }
        assertThat(other).as("outputs not refused").isEqualTo(Map.of("scope-words", "answered"));
        assertThat(refused).isGreaterThan(15);
    }

    // ------------------------------------------------------------------------------------------------------------------ kept images and answers

    private static List<Path> kept(Path root) throws Exception {
        try (Stream<Path> s = Files.walk(root)) {
            return s.filter(p -> p.toString().endsWith(".kept")).sorted().toList();
        }
    }

    /**
     * An image written by the engine 0.2.8, which did not read RUN_KIND, over the date with T2 cancelled in the day
     * ({@code intraday/book-0.2.8.kept}): the figure in it is the morning's 30. The engine does not find it: the date is refused.
     */
    @Test
    void imageOfAnEarlierDescriptorIsNotUsed() throws Exception {
        String in = "pnl-vector";
        byte[] image;
        try (InputStream s = getClass().getResourceAsStream("/intraday/book-0.2.8.kept")) {
            image = s.readAllBytes();
        }
        Map<String, Object> header = ImageFile.readHeader(Files.write(work.resolve("image"), image));
        Files.write(imageFolder().resolve(fileName(header)), image);
        Host h = host();
        Cases.Case c = h.date(of(in, List.of(t1(in), t2(in), cancel(in))), "mapped", "all");
        assertThat(header).containsEntry("engine", "market-risk").containsEntry("version", "0.2.8");
        try (KitHost.Opened o = h.kit().open(c, variation())) {
            assertThat(said(() -> h.kit().within(() -> o.session().ask(o.request("all", 0), o.control())))).startsWith("RSK-3170 ");
        }
    }

    /** The folder the kit keeps this date's images in, learnt from an image it writes there (and takes away again). */
    private Path imageFolder() throws Exception {
        assertThat(ask(of("pnl-vector", List.of(t1("pnl-vector"))), "mapped", "all")).isEqualTo("VaR 10.0");
        List<Path> made = kept(work.resolve("kept"));
        assertThat(made).hasSize(1);
        Files.delete(made.get(0));
        return made.get(0).getParent();
    }

    private static String fileName(Map<String, Object> header) {
        return com.ash.drishtiplatform.api.engine.host.KeptImages.safe(String.valueOf(header.get("name"))) + "-" + String.valueOf(header.get("digest")).substring(0, 32) + ".kept";
    }

    @Test
    void imageOfTheMorningRunIsNotUsedAfterAnUpdate() throws Exception {
        String in = "pnl-vector";
        assertThat(ask(of(in, List.of(t1(in), t2(in))), "mapped", "all")).isEqualTo("VaR 30.0");
        assertThat(kept(work.resolve("kept"))).as("the morning run's image is on disk").hasSize(1);
        assertThat(ask(of(in, List.of(t1(in), t2(in), cancel(in))), "mapped", "all")).startsWith("RSK-3170 ");
        assertThat(ask(of(in, List.of(t1(in), t2(in))), "mapped", "all")).as("the morning run again: from its image").isEqualTo("VaR 30.0");
        assertThat(kept(work.resolve("kept"))).hasSize(1);
    }

    /** A kept answer is found by its stamp alone: the stamp of the same question moves with the engine's version and with the date's rows. */
    @Test
    void keptAnswerOfAnEarlierDescriptorOrOfTheMorningRunIsNotUsed() throws Exception {
        String in = "pnl-vector";
        List<Map<String, Object>> morning = List.of(t1(in), t2(in));
        List<Map<String, Object>> updated = List.of(t1(in), t2(in), cancel(in));
        String now = stamp(host(), morning);
        assertThat(stamp(host(), morning)).as("the same question over the same rows").isEqualTo(now);
        assertThat(stamp(host(), updated)).isNotEqualTo(now);
        assertThat(stamp(host(earlier()), morning)).isNotEqualTo(now);
    }

    private static String stamp(Host h, List<Map<String, Object>> rows) throws Exception {
        try (KitHost.Opened o = h.kit().open(h.date(of("pnl-vector", rows), "heap", "all"), variation())) {
            return o.context().stamp(o.session().snapshot(), o.request("all", 0)).text();
        }
    }

    /** The engine under the version before this one's. */
    private static KitHost.Subject earlier() throws Exception {
        KitHost.Subject now = KitHost.of(MarketRiskEngine.class);
        Descriptor d;
        try (InputStream s = MarketRiskEngine.class.getResourceAsStream("/META-INF/drishti-engine/market-risk.engine.yaml")) {
            String yaml = new String(s.readAllBytes(), java.nio.charset.StandardCharsets.UTF_8);
            assertThat(yaml).contains("\nversion: " + now.descriptor().version() + "\n");
            d = Descriptors.parse(yaml.replace("\nversion: " + now.descriptor().version() + "\n", "\nversion: 0.2.8\n"));
        }
        return (KitHost.Subject) Proxy.newProxyInstance(KitHost.Subject.class.getClassLoader(), new Class<?>[] {KitHost.Subject.class},
                (p, m, a) -> m.getName().equals("descriptor") ? d : call(m, now, a));
    }
}
