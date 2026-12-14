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

package com.ash.drishtiplatform.risk.kernel;

import com.ash.drishtiplatform.quant.QuantException;
import com.ash.drishtiplatform.quant.simm.Simm;

/**
 * The one place where Drishti Quant's neutral refusals meet the platform's code catalogue (DRS-). Quant names a cause
 * ({@link QuantException.Reason}); this class gives it its code and builds the text the engines and the guides have always shown:
 * "DRS-5333 " followed by the detail, byte for byte.
 */
public final class QuantCodes {

    private QuantCodes() {}

    /** The code of a refusal reason. */
    public static String code(QuantException.Reason r) {
        return switch (r) {
            case FACTOR_DICTIONARY -> "DRS-5322";
            case SIMM_PARAMETERS -> "DRS-5333";
            case SIMM_LEFT_OUT -> "DRS-5331";
            case SIMM_NEEDS_IMPLIED_VOL -> "DRS-5336";
        };
    }

    /** The text of a thrown refusal: its code, a space, its detail. */
    public static String message(QuantException e) {
        return code(e.reason()) + " " + e.getMessage();
    }

    /** The same refusal as the plain argument error the engines have always thrown, with the coded text. */
    public static IllegalArgumentException coded(QuantException e) {
        return new IllegalArgumentException(message(e), e);
    }

    /** The text of an element SIMM left out. */
    public static String text(Simm.Refusal r) {
        return code(r.kind()) + " " + r.reason();
    }
}
