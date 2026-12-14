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

import com.ash.drishtiplatform.math.core.Mat;
import com.ash.drishtiplatform.math.core.MathException;
import com.ash.drishtiplatform.math.core.Vec;
import com.ash.drishtiplatform.math.linalg.QuadraticForms;
import com.ash.drishtiplatform.math.stats.distribution.Distribution;
import com.ash.drishtiplatform.math.stats.distribution.Distributions;

/**
 * Value-at-risk and expected shortfall from a distribution of the profit and loss given by its moments, the forms with no twin in
 * {@link ParametricVar}: Student's t scaled to the stated standard deviation, the Cornish-Fisher expansion and the normal portfolio with
 * its Euler components. Absorbed from Drishti Math's former {@code quant.risk.ParametricVar}. {@code mean} is the expected profit (the
 * result is a loss, so {@code -mean} enters), {@code sigma} the standard deviation, {@code c} the confidence level in (0, 1).
 */
public final class ParametricForms {
    private static final Distribution STANDARD_NORMAL = Distributions.normal(0, 1);

    private ParametricForms() {
    }

    private static void check(double mean, double sigma, double c) {
        if (Double.isNaN(mean) || Double.isInfinite(mean) || !(sigma >= 0) || Double.isInfinite(sigma)) {
            throw new MathException("need a finite mean and a finite standard deviation >= 0: " + mean + ", " + sigma);
        }
        if (!(c > 0 && c < 1)) {
            throw new MathException("the confidence level must lie in (0, 1): " + c);
        }
    }

    private static double tScale(double sigma, double nu) {
        if (!(nu > 2) || Double.isInfinite(nu)) {
            throw new MathException("the degrees of freedom must exceed 2 and be finite for the standard deviation to exist: " + nu);
        }
        return sigma * Math.sqrt((nu - 2) / nu);
    }

    /**
     * The value-at-risk of a Student t distribution with {@code nu} degrees of freedom scaled so that its standard deviation is {@code sigma}:
     * {@code -mean + sigma sqrt((nu - 2) / nu) t(c; nu)}. As {@code nu} grows it tends to the normal value-at-risk.
     */
    public static double studentTVar(double mean, double sigma, double nu, double c) {
        check(mean, sigma, c);
        return -mean + tScale(sigma, nu) * Distributions.studentT(nu).quantile(c);
    }

    /** The expected shortfall of the scaled Student t: {@code -mean + s f(q) (nu + q^2) / ((nu - 1)(1 - c))} for {@code q = t(c; nu)}, {@code s = sigma sqrt((nu - 2)/nu)}. */
    public static double studentTExpectedShortfall(double mean, double sigma, double nu, double c) {
        check(mean, sigma, c);
        double s = tScale(sigma, nu);
        Distribution t = Distributions.studentT(nu);
        double q = t.quantile(c);
        return -mean + s * t.pdf(q) * (nu + q * q) / ((nu - 1) * (1 - c));
    }

    /**
     * The Cornish-Fisher value-at-risk: the normal quantile {@code z} corrected for skewness {@code S} and excess kurtosis {@code K},
     * {@code z + (z^2 - 1) S / 6 + (z^3 - 3z) K / 24 - (2 z^3 - 5 z) S^2 / 36}, then {@code -mean + sigma z_cf}. The expansion is only
     * usable while it is increasing in {@code z}; where the derivative at {@code z} is not positive (heavy skewness or kurtosis) the
     * call is refused in words.
     */
    public static double cornishFisherVar(double mean, double sigma, double skewness, double excessKurtosis, double c) {
        check(mean, sigma, c);
        if (Double.isNaN(skewness) || Double.isNaN(excessKurtosis) || Double.isInfinite(skewness) || Double.isInfinite(excessKurtosis)) {
            throw new MathException("the skewness and the excess kurtosis must be finite: " + skewness + ", " + excessKurtosis);
        }
        double z = STANDARD_NORMAL.quantile(c);
        double slope = 1 + z * skewness / 3 + (3 * z * z - 3) * excessKurtosis / 24 - (6 * z * z - 5) * skewness * skewness / 36;
        if (!(slope > 0)) {
            throw new MathException("the Cornish-Fisher expansion is not increasing at the " + c + " quantile for skewness " + skewness
                    + " and excess kurtosis " + excessKurtosis + ": it does not give a quantile");
        }
        double zcf = z + (z * z - 1) * skewness / 6 + (z * z * z - 3 * z) * excessKurtosis / 24 - (2 * z * z * z - 5 * z) * skewness * skewness / 36;
        return -mean + sigma * zcf;
    }

    private static double portfolioSigma(Vec exposures, Mat cov) {
        return QuadraticForms.root(exposures, cov);
    }

    /** The normal value-at-risk of a portfolio of exposures {@code w} with covariance {@code cov} of the risk factors, mean zero: {@code z(c) sqrt(w' cov w)}. */
    public static double normalPortfolioVar(Vec exposures, Mat cov, double c) {
        check(0, 0, c);
        return STANDARD_NORMAL.quantile(c) * portfolioSigma(exposures, cov);
    }

    /**
     * The component value-at-risk of each exposure under the normal model: {@code z(c) w_i (cov w)_i / sqrt(w' cov w)}. The components
     * add up to {@link #normalPortfolioVar} and each is the derivative of it with respect to scaling that exposure (Euler allocation).
     */
    public static double[] componentNormalVar(Vec exposures, Mat cov, double c) {
        check(0, 0, c);
        double z = STANDARD_NORMAL.quantile(c);
        double[] share = QuadraticForms.eulerShares(exposures, cov);
        for (int i = 0; i < share.length; i++) {
            share[i] *= z;
        }
        return share;
    }
}
