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
/**
 * The risk kernel's side of the BLAS seam: what an engine instance binds ({@link com.ash.drishtiplatform.risk.kernel.linalg.LinearAlgebraBinding}) and
 * its health in the engine API's words. The kernels themselves (Java, OpenBLAS, the guards, the self-test) are drishti-math's
 * ({@code com.ash.drishtiplatform.math.spi.ArrayBlas}); nothing of them is copied here.
 */
package com.ash.drishtiplatform.risk.kernel.linalg;
