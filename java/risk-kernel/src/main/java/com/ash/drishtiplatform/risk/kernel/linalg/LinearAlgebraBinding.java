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
import com.ash.drishtiplatform.math.spi.MathHealth;
import com.ash.drishtiplatform.math.spi.NativeInfo;
import com.ash.drishtiplatform.api.engine.Health;
import java.time.Instant;

/**
 * What an engine instance binds as its {@link ArrayBlas} (the BLAS seam of drishti-math) and the health adapter from drishti-math's
 * {@link MathHealth} to the engine API's {@link Health}.
 *
 * <ul>
 *   <li>option {@code auto} (the default): {@link DrishtiMath#arrayBlas()}, which serves OpenBLAS where the host's library loaded and passed its
 *       self-test, else Java, <b>loudly</b>: {@link Choice#health} is {@code DEGRADED} with the reason;
 *   <li>option {@code java}: {@link DrishtiMath#javaArrayBlas()}: nothing native is consulted and nothing warns.
 * </ul>
 *
 * <p>Nothing about BLAS ever stops an engine. The bound reference follows drishti-math's live switch and circuit breaker. Results do not depend on
 * the choice beyond the parity bound (relative 1e-12). The host names the library's unpack folder ({@code org.bytedeco.javacpp.cachedir}).
 */
public final class LinearAlgebraBinding {

    private LinearAlgebraBinding() {}

    /**
     * What was bound.
     *
     * @param la the kernels the engine's sums use
     * @param chosenJava true when the engine's option forced Java (a choice, not a fallback)
     */
    public record Choice(ArrayBlas la, boolean chosenJava) {

        /** True while OpenBLAS answers (false on Java, chosen or fallen back). */
        public boolean isNative() {
            return la.isNative();
        }

        /** The bundled OpenBLAS's version, or null on Java. */
        public String version() {
            if (!isNative()) {
                return null;
            }
            for (NativeInfo n : DrishtiMath.natives()) {
                if (n.serving() && "openblas".equals(n.name())) {
                    return n.version();
                }
            }
            return null;
        }

        /** Why Java serves, in words ({@code chosen} when the option forced it), or null while OpenBLAS answers. */
        public String reason() {
            if (isNative()) {
                return null;
            }
            if (chosenJava) {
                return "chosen";
            }
            MathHealth h = DrishtiMath.health();
            return h.reasons().isEmpty() ? "OpenBLAS not bound" : String.join("; ", h.reasons());
        }

        /** {@code OpenBLAS 0.3.26} or {@code Java (reason)}: the log line and the engine's note. */
        public String summary() {
            return isNative() ? "OpenBLAS" + (version() == null ? "" : " " + version()) : "Java (" + reason() + ")";
        }

        /**
         * The linear algebra's health in the engine API's words: {@code UP} on OpenBLAS and when Java was chosen; {@code DEGRADED} with the reasons when
         * {@code auto} fell back to Java or a breaker tripped (the engine keeps serving: the Java path gives the same figures, slower).
         */
        public Health health(Instant at) {
            return chosenJava ? Health.up(at) : adapt(DrishtiMath.health(), at);
        }
    }

    /** The binding for an engine's option; never throws. */
    public static Choice choose(boolean java) {
        return java ? new Choice(DrishtiMath.javaArrayBlas(), true) : new Choice(DrishtiMath.arrayBlas(), false);
    }

    /** drishti-math's health in the engine API's: the states map one to one ({@code UP}, {@code DEGRADED}, {@code DOWN}), the reasons carry over. */
    public static Health adapt(MathHealth h, Instant at) {
        return switch (h.state()) {
            case UP -> Health.up(at);
            case DEGRADED -> Health.degraded(at, h.reasons());
            case DOWN -> Health.down(at, h.reasons().toArray(new String[0]));
        };
    }
}
