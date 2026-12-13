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
package com.ash.drishtiplatform.risk.kernel.linalg;

import com.ash.drishtiplatform.math.spi.ArrayBlas;
import com.ash.drishtiplatform.math.spi.DrishtiMath;

/** The bundled OpenBLAS for a test (shared with the lines of business through the kernel's test JAR), or null where it cannot load. */
public final class NativeForTest {

    private NativeForTest() {}

    /** drishti-math's native array kernels (their unpack folder is the surefire's {@code org.bytedeco.javacpp.cachedir}), or null: the test skips its native half. */
    public static ArrayBlas orNull() {
        ArrayBlas a = DrishtiMath.arrayBlas();
        return a.isNative() ? a : null;
    }
}
