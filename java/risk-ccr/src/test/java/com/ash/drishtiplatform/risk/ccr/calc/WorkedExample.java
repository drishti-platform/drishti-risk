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
package com.ash.drishtiplatform.risk.ccr.calc;

import com.ash.drishtiplatform.quant.exposure.CsaTerms;
import com.ash.drishtiplatform.quant.exposure.ExposureGrid;
import java.time.LocalDate;
import java.util.List;

/** The worked example of EXPOSURE_GUIDE.md section 2.1 as data (the same numbers as Drishti Quant's ExposureMathTest): the what-if parity test builds on it. */
final class WorkedExample {

    private WorkedExample() {}

    static final LocalDate BD = LocalDate.of(2026, 1, 2);
    /** Three look-back points and three primary points, interleaved: L1 P1 L2 P2 L3 P3. */
    static final ExposureGrid GRID = ExposureGrid.of(BD, List.of(BD.plusDays(80), BD.plusDays(91), BD.plusDays(170), BD.plusDays(182),
            BD.plusDays(350), BD.plusDays(365)), List.of("LOOKBACK", "PRIMARY", "LOOKBACK", "PRIMARY", "LOOKBACK", "PRIMARY"), List.of(1, -1, 3, -1, 5, -1),
            null);
    static final double[] TIMES = {0.25, 0.5, 1.0};
    static final int P = 4;
    // the worked example: trades A and B on 4 paths at t1, t2, t3; the look-back values L of the set
    static final double[][] A = {{3, -2, 3, 0}, {5, -1, 4, -2}, {2, -3, 6, -1}};
    static final double[][] B = {{-1, 1, -2, 1}, {-1, 2, 0, 0}, {1, 1, -1, -2}};
    static final double[][] L = {{1, -1, 0, 1}, {2, 0, 3, -1}, {3, -1, 4, -3}};

    /** A trade's (or the set's) G x P matrix: the look-back rows, then the primary rows, in grid order. */
    static double[] matrix(double[][] look, double[][] primary) {
        double[] m = new double[6 * P];
        for (int i = 0; i < 3; i++) {
            System.arraycopy(look[i], 0, m, (2 * i) * P, P);
            System.arraycopy(primary[i], 0, m, (2 * i + 1) * P, P);
        }
        return m;
    }

    static double[][] sum(double[][] a, double[][] b) {
        double[][] out = new double[3][P];
        for (int i = 0; i < 3; i++) {
            for (int j = 0; j < P; j++) {
                out[i][j] = a[i][j] + b[i][j];
            }
        }
        return out;
    }

    static final CsaTerms CSA = new CsaTerms("CSA-X", 1, 1, 0, 0, 0, 0, 10, 1, true, 0, 0);
}
