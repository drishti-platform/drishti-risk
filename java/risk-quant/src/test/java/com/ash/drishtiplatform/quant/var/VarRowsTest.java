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

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

/** The one rule of a row that cannot be used (VAR_GUIDE.md section 8.4): both VaR routes ask it. */
class VarRowsTest {

    @Test
    void aValueAnywhereInTheVectorThatIsNotANumberIsFound() {
        assertThat(VarRows.firstNotFinite(new double[] {1, 2, 3}, 3)).isEqualTo(-1);
        assertThat(VarRows.firstNotFinite(new double[] {Double.NaN, 2, 3}, 3)).isZero();
        assertThat(VarRows.firstNotFinite(new double[] {1, 2, Double.POSITIVE_INFINITY}, 3)).isEqualTo(2);
        assertThat(VarRows.firstNotFinite(new double[] {1, 2, Double.NaN}, 2)).as("only the row's own length").isEqualTo(-1);
    }

    @Test
    void aCurrencyIsItsCodeInCapitalsWithoutSpaces() {
        assertThat(VarRows.currencyFault("EUR")).isNull();
        assertThat(VarRows.currencyFault(null)).as("no currency: left out, never taken as USD").isEqualTo("has no CURRENCY and its values need one");
        for (String bad : new String[] {"eur", "Eur", " EUR", "EUR ", "E UR", ""}) {
            assertThat(VarRows.currencyFault(bad)).as(bad).contains("'" + bad + "'", "capital letters with no spaces");
        }
    }

    @Test
    void aRowNamesItsSetAndOnlySuppliedFxConvertsIt() {
        assertThat(VarRows.namesSet("HS-4")).isTrue();
        assertThat(VarRows.namesSet(null)).isFalse();
        assertThat(VarRows.namesSet(" ")).isFalse();
        assertThat(VarRows.convertsRows("supplied")).isTrue();
        assertThat(VarRows.convertsRows("base")).isTrue();
        assertThat(VarRows.convertsRows("derived")).isFalse();
    }
}
