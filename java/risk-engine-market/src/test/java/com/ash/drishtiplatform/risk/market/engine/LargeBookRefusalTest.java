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
import com.ash.drishtiplatform.api.engine.EngineException.Kind;
import org.junit.jupiter.api.Test;

/** A book of a million vector rows asks for 16 MB + 1,536 bytes a row (about 1.5 GB) and, refused, is told what to do. */
class LargeBookRefusalTest {

    @Test
    void aMillionRowsAskForAboutOnePointFiveGigabytesAndTheRefusalSaysWhatToDo() {
        long rows = 1_000_000;
        long need = MarketSession.keptNeed(rows);
        assertThat(need).isEqualTo(16L * 1024 * 1024 + 1_536L * rows);
        EngineException host = new EngineException("ENG-5002", Kind.LIMIT, "the memory budget cannot give 1465.0 MB for x: 3.0 MB of 256.0 MB are held.");
        EngineException told = MarketSession.refusalInWords(host, rows, need);
        assertThat(told.code()).isEqualTo("ENG-5002");
        assertThat(told.kind()).isEqualTo(Kind.LIMIT);
        assertThat(told.getMessage()).contains("1,000,000 vector rows", "1,481 MB", "1,536 bytes a row", "3.0 MB of 256.0 MB are held", "-Xmx",
                "DRISHTI_MARKET_RISK_MEMORY_MB");
        assertThat(told.getCause()).isSameAs(host);
    }
}
