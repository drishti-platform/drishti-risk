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

package com.ash.drishtiplatform.risk.ccr;

import static org.assertj.core.api.Assertions.assertThat;

import com.ash.drishtiplatform.api.engine.text.StrictYaml;
import com.ash.drishtiplatform.quant.frtb.FrtbParams;
import com.ash.drishtiplatform.quant.simm.SimmParams;
import com.ash.drishtiplatform.tools.codec.Hashes;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.HexFormat;
import java.util.Map;
import org.junit.jupiter.api.Test;

/**
 * Drishti Quant hashes its parameter files with the JDK ({@code MessageDigest}, {@code HexFormat}); the platform's earlier
 * {@code Hashes} (tools-codec) must give the same hex, so every recorded parameter hash stays valid (the R3 seam of the quant plan).
 */
class QuantHashTest {

    @Test
    void theSimmFileHashEqualsTheCodecHash() throws Exception {
        byte[] yaml = "version: H1\nnote: a\n".getBytes(StandardCharsets.UTF_8);
        SimmParams p = SimmParams.lenient(yaml, StrictYaml::read);
        assertThat(p.hash).isEqualTo(Hashes.sha256Hex(yaml)).hasSize(64);
    }

    @Test
    void theFrtbHashEqualsTheCodecHashOfTheTwoFiles() throws Exception {
        byte[] sbm = FrtbParams.builtIn(FrtbParams.SBM_RESOURCE);
        byte[] drc = FrtbParams.builtIn(FrtbParams.DRC_RESOURCE);
        MessageDigest md = Hashes.digest("SHA-256");
        md.update(sbm);
        md.update((byte) 0);
        md.update(drc);
        assertThat(FrtbParams.parse(sbm, drc, Map.of(), StrictYaml::readMap).hash).isEqualTo(HexFormat.of().formatHex(md.digest()));
    }
}
