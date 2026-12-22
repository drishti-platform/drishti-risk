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
package com.ash.drishtiplatform.quant.var;

import java.util.Locale;

/**
 * The one rule of a scenario row that cannot be used, on every route that computes VaR (the market-risk engine and a host's own loader):
 * such a row is left out of every figure, counted and named. A row is left out when it names no scenario set, when a value of its vector is
 * not a finite number (anywhere in the vector, inside the VaR window or not), when its currency is not written as a code (capital letters,
 * no spaces), or when its currency has no scenario FX that was supplied (rates derived from an FX history convert no row).
 */
public final class VarRows {

    /** The source of scenario FX supplied with the batch. */
    public static final String SUPPLIED = "supplied";
    /** The source of the reporting currency's own rates (1 everywhere). */
    public static final String BASE = "base";

    private VarRows() {
    }

    /** The first place in {@code v[0..length)} that holds no finite number, or -1. */
    public static int firstNotFinite(double[] v, int length) {
        for (int j = 0; j < length; j++) {
            if (!Double.isFinite(v[j])) {
                return j;
            }
        }
        return -1;
    }

    /** True when the row names its scenario set: its values are of that set's scenarios. */
    public static boolean namesSet(String setId) {
        return setId != null && !setId.isBlank();
    }

    /**
     * Why a row's currency cannot be used as written, or null: a currency is its code in capital letters with no spaces ({@code EUR}, never
     * {@code eur} or {@code " EUR"}). No currency at all leaves the row out too: it is never taken as USD.
     */
    public static String currencyFault(String currency) {
        if (currency == null) {
            return "has no CURRENCY and its values need one";           // never taken as USD: the row is left out and counted
        }
        boolean spaces = currency.isEmpty() || currency.chars().anyMatch(Character::isWhitespace);
        if (!spaces && currency.equals(currency.toUpperCase(Locale.ROOT))) {
            return null;
        }
        return "has the CURRENCY '" + currency + "' and a currency is its code in capital letters with no spaces";
    }

    /** True when rates of {@code source} may convert a row's values: scenario FX the batch supplied, or the reporting currency's own. */
    public static boolean convertsRows(String source) {
        return SUPPLIED.equals(source) || BASE.equals(source);
    }
}
