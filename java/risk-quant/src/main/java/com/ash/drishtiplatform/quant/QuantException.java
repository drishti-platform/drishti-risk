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

package com.ash.drishtiplatform.quant;

/**
 * A refusal raised inside Drishti Quant. The library knows no host and no code catalogue: it names the cause ({@link Reason}) and says
 * what is wrong ({@link #getMessage()}); the engine or application that called it maps the reason to its own code and prefixes it. An
 * {@link IllegalArgumentException}, so a caller that only catches the argument error keeps working.
 */
public final class QuantException extends IllegalArgumentException {

    /** What was refused. */
    public enum Reason {
        /** A risk-factor dictionary with a clash (names or source names). */
        FACTOR_DICTIONARY
    }

    private final Reason reason;

    public QuantException(Reason reason, String detail) {
        super(detail);
        this.reason = reason;
    }

    public QuantException(Reason reason, String detail, Throwable cause) {
        super(detail, cause);
        this.reason = reason;
    }

    public Reason reason() {
        return reason;
    }
}
