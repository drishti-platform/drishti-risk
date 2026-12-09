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

import static com.ash.drishtiplatform.risk.market.engine.MarketBookReservationTest.ask;
import static com.ash.drishtiplatform.risk.market.engine.MarketBookReservationTest.given;
import static com.ash.drishtiplatform.risk.market.engine.MarketBookReservationTest.variation;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.ash.drishtiplatform.api.engine.EngineException;
import com.ash.drishtiplatform.api.engine.tck.Cases;
import com.ash.drishtiplatform.api.engine.tck.KitHost;
import com.ash.drishtiplatform.api.engine.tck.RachanaEl;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * A date whose vector rows belong to a scenario set other than the date's (and not a declared stress set) is refused (ENG-3006) with
 * both sets named, as the host's own loader refuses it (VAR_INCONSISTENT_DATE); the engine never skips those rows and answers.
 */
class MarketInconsistentDateTest {

    @TempDir
    Path work;

    @Test
    void aVectorOfAnotherSetRefusesTheDateNamingBothSets() throws Exception {
        KitHost host = new KitHost(KitHost.of(MarketRiskEngine.class), work, new RachanaEl());
        Cases.Case c = given(host, "heap", 20, null);
        Map<String, Object> stray = new HashMap<>(c.given().rows().get("pnl-vector").get(0));
        stray.put("VECTOR_ID", "STRAY");
        stray.put("SCENARIO_SET_ID", "HS-STRESS-2008");
        c.given().rows().get("pnl-vector").add(stray);
        try (KitHost.Opened o = host.open(c, variation(256L << 20))) {
            assertThatThrownBy(() -> ask(host, o, c, "USD", 0, o.control())).isInstanceOfSatisfying(EngineException.class, e -> {
                assertThat(e.code()).isEqualTo("ENG-3006");
                assertThat(e.kind()).isEqualTo(EngineException.Kind.REFUSED);
                assertThat(e.getMessage()).contains("HS-STRESS-2008", "HS-509");
            });
        }
    }

    @Test
    void aDateOfOneSetIsAnswered() throws Exception {
        KitHost host = new KitHost(KitHost.of(MarketRiskEngine.class), work, new RachanaEl());
        Cases.Case c = given(host, "heap", 20, null);
        try (KitHost.Opened o = host.open(c, variation(256L << 20))) {
            assertThat(ask(host, o, c, "USD", 0, o.control()).table("headline").rows()).isPositive();
        }
    }
}
