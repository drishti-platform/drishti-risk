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

import com.ash.drishtiplatform.quant.GoldenSupport;
import com.ash.drishtiplatform.quant.QuantGoldenCcrTest;
import com.ash.drishtiplatform.risk.kernel.QuantCodes;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

/**
 * The golden vectors of the counterparty half of Drishti Quant, replayed byte for byte with the platform's one code table: a refusal
 * of Quant is told as {@link QuantCodes#message}, the text the golden line recorded before the move (the case and the file are
 * risk-quant's test code, shared through its test JAR). Nothing is stripped or skipped.
 */
class QuantGoldenCcrReplayTest {

    @BeforeAll
    static void withTheCodeTable() {
        GoldenSupport.coded = QuantCodes::message;
    }

    @AfterAll
    static void withoutIt() {
        GoldenSupport.coded = null;
    }

    @Test
    void theGoldenVectorsReplayBitForBit() throws Exception {
        QuantGoldenCcrTest.replay();
    }
}
