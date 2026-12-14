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

import java.nio.file.Path;
import java.util.jar.JarFile;
import org.junit.jupiter.api.Test;

/** Drishti Math and its natives are the host's (engine SPEC 17.1): the merged engine JAR carries no class of either, and its descriptor states the Drishti Math it was built against. */
class MarketJarHoldsNoMathIT {

    @Test
    void theJarCarriesNeitherDrishtiMathNorItsNativesAndTheDescriptorStatesMath() throws Exception {
        try (JarFile jar = new JarFile(Path.of(System.getProperty("engine.jar")).toFile())) {
            assertThat(jar.stream().map(e -> e.getName()).filter(n -> n.startsWith("com/ash/drishtiplatform/math/") || n.startsWith("org/bytedeco/"))).isEmpty();
            // Drishti Quant is the engine's own, bundled, never the host's (the quant tier, docs/quant/README.md)
            assertThat(jar.getEntry("com/ash/drishtiplatform/quant/var/VarMath.class")).isNotNull();
            String yaml = new String(jar.getInputStream(jar.stream().filter(e -> e.getName().endsWith(".engine.yaml")).findFirst().orElseThrow()).readAllBytes(),
                    java.nio.charset.StandardCharsets.UTF_8);
            assertThat(yaml).containsPattern("platform: \\{[^}]*math: \"0\\.[0-9]+\"");
        }
    }
}
