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

import com.ash.drishtiplatform.api.engine.Health;
import com.ash.drishtiplatform.api.engine.tck.Cases;
import com.ash.drishtiplatform.api.engine.tck.KitHost;
import com.ash.drishtiplatform.api.engine.tck.RachanaEl;
import com.ash.drishtiplatform.math.spi.DrishtiMath;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** The engine's health stays UP when linear algebra falls back to Java: the warning and the note say so, the health is the lifecycle's (i10b), and the host's switch flips the note. */
class MarketLinearAlgebraHealthTest {

    @TempDir
    Path work;

    @Test
    void healthIsUpWhenJavaServesAndTheNoteNamesIt() throws Exception {
        DrishtiMath.Mode before = DrishtiMath.mode();
        try {
            DrishtiMath.setMode(DrishtiMath.Mode.JAVA);
            KitHost host = new KitHost(KitHost.of(MarketRiskEngine.class), work, new RachanaEl());
            Cases.Case c = MarketBookReservationTest.given(host, "heap", 20, null);
            try (KitHost.Opened o = host.open(c, MarketBookReservationTest.variation(0))) {
                assertThat(o.engine().health().state()).isEqualTo(Health.State.UP);
                assertThat(o.engine().notes()).anyMatch(n -> n.startsWith("linear algebra: Java ("));
                DrishtiMath.setMode(DrishtiMath.Mode.AUTO);
                assertThat(o.engine().health().state()).isEqualTo(Health.State.UP);
                assertThat(o.engine().notes()).anyMatch(n -> n.startsWith("linear algebra: ") && (n.contains("OpenBLAS") || n.contains("Java (")));
            }
        } finally {
            DrishtiMath.setMode(before);
        }
    }

    @Test
    void theHostsMathIsTheEnginesClass() {
        assertThat(MarketRiskEngine.class.getClassLoader().getResource(DrishtiMath.class.getName().replace('.', '/') + ".class"))
                .isEqualTo(DrishtiMath.class.getClassLoader().getResource(DrishtiMath.class.getName().replace('.', '/') + ".class"));
    }
}
