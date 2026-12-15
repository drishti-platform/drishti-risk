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
import com.ash.drishtiplatform.api.engine.host.KeptImages;
import com.ash.drishtiplatform.api.engine.tck.Cases;
import com.ash.drishtiplatform.api.engine.tck.KitHost;
import com.ash.drishtiplatform.api.engine.tck.RachanaEl;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * The host's disk bound ({@code ENG-5003}) met while a kept book's rows stream to the scratch: the ask is refused in the host's words
 * (not {@code ENG-9000}), nothing of the build is left on disk, the engine stays up, and the next ask with room builds. The rows of
 * 2,000 positions by 4,500 scenarios are 72 MB, past the host's first check at 64 MB.
 */
class MarketScratchRefusalTest {

    @TempDir
    Path work;

    static KeptImages kept(KitHost.Opened o) throws Exception {
        java.lang.reflect.Field f = KitHost.Opened.class.getDeclaredField("kept");
        f.setAccessible(true);
        return (KeptImages) f.get(o);
    }

    static long parts(Path dir) throws Exception {
        try (Stream<Path> s = Files.walk(dir)) {
            return s.filter(p -> p.getFileName().toString().endsWith(".part")).count();
        }
    }

    @Test
    void aDiskThatCannotHoldTheBuildRefusesTheAskInTheHostsWordsAndTheNextAskBuilds() throws Exception {
        KitHost host = new KitHost(KitHost.of(MarketRiskEngine.class), work, new RachanaEl());
        Cases.Case c = given(host, "mapped", 2_000, 4_500, null);
        try (KitHost.Opened o = host.open(c, variation(768L << 20))) {
            kept(o).room((dir, written) -> {
                throw new EngineException("ENG-5003", EngineException.Kind.LIMIT, "the kept images' disk cannot hold this build: about 0.04 GB more, 1.00 GB free in "
                        + dir + " (guard: drishti.disk.min-free-gb)", java.util.Map.of(), null);
            });
            assertThatThrownBy(() -> ask(host, o, c, "USD", 0, o.control())).isInstanceOf(EngineException.class)
                    .hasMessageContaining("the kept images' disk cannot hold this build").extracting(e -> ((EngineException) e).code())
                    .isEqualTo("ENG-5003");
            assertThat(parts(work)).as("no part or scratch file is left").isZero();
            assertThat(o.engine().health().state()).as("a refusal is not a fault").isEqualTo(Health.State.UP);
            assertThat(o.context().budget().used()).as("the build's reservation is given back").isZero();
            kept(o).room(null);                                         // the disk has room again
            assertThat(ask(host, o, c, "USD", 0, o.control()).table("headline").rows()).isPositive();
            assertThat(parts(work)).isZero();
            assertThat(o.engine().health().state()).isEqualTo(Health.State.UP);
        }
    }
}
