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
import com.ash.drishtiplatform.api.engine.Health;
import com.ash.drishtiplatform.api.engine.host.HostControl;
import com.ash.drishtiplatform.api.engine.tck.Cases;
import com.ash.drishtiplatform.api.engine.tck.KitHost;
import com.ash.drishtiplatform.api.engine.tck.RachanaEl;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** A cancel met while the kept book's vectors are read into the scratch: {@code ENG-5010}, no file left, the engine up. */
class MarketScratchCancelTest {

    @TempDir
    Path work;

    @Test
    void aCancelDuringTheReadEndsTheAskWithEng5010AndLeavesNoFile() throws Exception {
        KitHost host = new KitHost(KitHost.of(MarketRiskEngine.class), work, new RachanaEl());
        HostControl[] cancel = {null};
        Cases.Case c = given(host, "mapped", 2_000, cancel);
        try (KitHost.Opened o = host.open(c, variation(768L << 20))) {
            cancel[0] = o.control();
            HostControl asking = cancel[0];
            assertThatThrownBy(() -> ask(host, o, c, "USD", 0, asking)).isInstanceOf(EngineException.class)
                    .extracting(e -> ((EngineException) e).code()).isEqualTo("ENG-5010");
            assertThat(MarketScratchRefusalTest.parts(work)).as("no part or scratch file is left").isZero();
            assertThat(o.engine().health().state()).isEqualTo(Health.State.UP);
            cancel[0] = null;
            assertThat(ask(host, o, c, "USD", 0, o.control()).table("headline").rows()).isPositive();
        }
    }
}
