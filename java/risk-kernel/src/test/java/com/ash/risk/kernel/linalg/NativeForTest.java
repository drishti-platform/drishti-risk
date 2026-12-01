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
package com.ash.risk.kernel.linalg;

import java.nio.file.Path;

/** The bundled OpenBLAS for a test (shared with the lines of business through the kernel's test JAR), or null where it cannot load. */
public final class NativeForTest {

    private NativeForTest() {}

    /** The bundled OpenBLAS unpacked under the test JVM's temporary folder (surefire's {@code target/tmp}), or null: the test skips its native half. */
    public static LinearAlgebra orNull() {
        try {
            return NativeBlas.load(Path.of(System.getProperty("java.io.tmpdir"), "native-cache"));
        } catch (BlasUnavailableException e) {
            return null;
        }
    }
}
