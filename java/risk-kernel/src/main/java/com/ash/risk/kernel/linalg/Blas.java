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
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.function.Supplier;

/**
 * What an engine instance binds as its {@link LinearAlgebra} (HIGH_PERFORMANCE_NATIVE.md section 6.3), from its option:
 *
 * <ul>
 *   <li>{@code auto} (the default): the host's OpenBLAS when it loads and passes its check; else Java, <b>loudly</b>: the status is
 *       {@code DEGRADED} with the reason;
 *   <li>{@code java}: Java only, chosen: nothing native is loaded and nothing warns.
 * </ul>
 *
 * <p>Nothing about BLAS ever stops an engine: a platform with no bundled build (anything but 64-bit Linux or Windows on x86-64) is not
 * even tried. Results do not depend on the choice beyond the parity bound (relative 1e-12). There is no process-wide binding: the choice
 * is the instance's ({@link #choose}).
 */
public final class Blas {

    /** {@code drishti.native.blas.mode}. */
    public enum Mode {
        AUTO, JAVA;

        /** {@code java}, else {@code auto} (blank, {@code auto}, or a word it does not know: see {@link #known}). */
        public static Mode of(String s) {
            return s != null && s.trim().equalsIgnoreCase("java") ? JAVA : AUTO;
        }

        /** True for blank, {@code auto} and {@code java}; anything else is read as {@code auto} and said in the status. */
        public static boolean known(String s) {
            return s == null || s.isBlank() || s.trim().equalsIgnoreCase("auto") || s.trim().equalsIgnoreCase("java");
        }

        public String text() {
            return name().toLowerCase(Locale.ROOT);
        }
    }

    /**
     * What was chosen and why.
     *
     * @param mode the mode asked
     * @param implementation {@code openblas} or {@code java}
     * @param library the native library loaded (in the JavaCPP cache), or null
     * @param version the bundled OpenBLAS's version, or null
     * @param threads OpenBLAS's threads per call (1), or 0 on Java
     * @param reason why Java serves (chosen, or what failed in {@code auto}), or null
     */
    public record Status(Mode mode, String implementation, String library, String version, int threads, String reason) {

        public boolean isNative() {
            return "openblas".equals(implementation);
        }

        /** {@code auto} fell back to Java: warn, alert, notice, health {@code DEGRADED}. {@code java} chosen is not degraded. */
        public boolean degraded() {
            return mode == Mode.AUTO && !isNative();
        }

        /** {@code OK} or {@code DEGRADED} (never down: the Java path gives the same results, slower). */
        public String health() {
            return degraded() ? "DEGRADED" : "OK";
        }

        /** {@code native (bundled OpenBLAS 0.3.26)} or {@code java (reason)}: the status line, the log and the health row. */
        public String summary() {
            return isNative() ? "native (bundled OpenBLAS" + (version == null ? "" : " " + version) + ")" : "java (" + reason + ")";
        }

        /** The start-up log line and {@code drishti.py server health}'s BLAS line. */
        public String line() {
            return "BLAS: mode " + mode.text() + ", " + summary() + (isNative() ? ", " + threads + " thread per call" : "");
        }

        /**
         * The warning banner of an {@code auto} fallback (logged at WARN, one line each): what failed, why, what it means, how to fix it,
         * how to silence it. Empty when not degraded.
         */
        public List<String> banner() {
            if (!degraded()) {
                return List.of();
            }
            return List.of(
                    "************************************************************************************************",
                    "NATIVE BLAS NOT LOADED: drishti.native.blas.mode is auto and the bundled OpenBLAS could not be used.",
                    "Reason: " + reason,
                    "Running on the pure-Java path: results identical (within 1e-12), slower for many-scope VaR/ES, exposure and FRTB.",
                    "Fix: a 64-bit Java on Linux or Windows x86-64; the native cache writable (drishti.native.cache-dir, default",
                    "     <data>/native-cache); the openblas jars in the server's lib folder. See docs/guides/OPERATIONS_GUIDE.md section 2.1.",
                    "Silence: set drishti.native.blas.mode: java (Java chosen: no warning).",
                    "************************************************************************************************");
        }

        /** For Admin -> Health and {@code GET /api/v1/admin/health} ({@code native.blas}). */
        public Map<String, Object> toMap() {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("status", health());
            m.put("mode", mode.text());
            m.put("implementation", implementation);
            m.put("native", isNative());
            m.put("library", library);
            m.put("version", version);
            m.put("threads", threads);
            m.put("reason", reason);
            m.put("summary", summary());
            m.put("line", line());
            return m;
        }
    }

    /**
     * The settings of a binding.
     *
     * @param mode {@code drishti.native.blas.mode}
     * @param cacheDir where the bundled library is unpacked ({@code drishti.native.cache-dir}, under the data folder)
     * @param maxCallBytes the most operand bytes one native call may take, larger calls run on Java ({@code drishti.native.blas.max-call-mb})
     * @param maxNativeBytes JavaCPP's off-heap bound ({@code drishti.native.max-bytes-mb}; 0: its default)
     */
    public record Settings(Mode mode, Path cacheDir, long maxCallBytes, long maxNativeBytes) {
    }

    /** What was bound: the implementation, the status at binding, and the guard (null on Java). */
    record Binding(LinearAlgebra la, Status status, GuardedBlas guard) {

        Binding(LinearAlgebra la, Status status) {
            this(la, status, null);
        }

        /**
         * The status now: a tripped breaker turns a native binding into Java with the reason (degraded).
         */
        Status now() {
            String t = guard == null ? null : guard.tripped();
            return t == null ? status : new Status(status.mode(), "java", null, status.version(), 0, "OpenBLAS switched off for this run: " + t);
        }
    }

    private Blas() {}

    /** The choice for a set of settings (tests ask it for each mode). */
    static Binding select(Settings st) {
        return select(st, () -> NativeBlas.load(st.cacheDir(), st.maxNativeBytes()));
    }

    /** {@link #select(Settings)} with the native implementation from {@code loader} (tests hand in one that fails or lies). */
    static Binding select(Settings st, Supplier<LinearAlgebra> loader) {
        Mode mode = st.mode();
        if (mode == Mode.JAVA) {
            return new Binding(JavaBlas.INSTANCE, new Status(mode, "java", null, null, 0, "drishti.native.blas.mode is java"));
        }
        String platform = NativeBlas.unsupported(System.getProperty("os.name", ""), System.getProperty("os.arch", ""),
                System.getProperty("sun.arch.data.model"));
        if (platform != null) {                                           // 32-bit, ARM, macOS...: nothing bundled, nothing tried
            return new Binding(JavaBlas.INSTANCE, new Status(mode, "java", null, null, 0, platform));
        }
        LinearAlgebra nb;
        try {
            nb = loader.get();
        } catch (BlasUnavailableException e) {
            return new Binding(JavaBlas.INSTANCE, new Status(mode, "java", null, null, 0, e.reason()));
        } catch (RuntimeException | LinkageError e) {                    // never stops the server
            return new Binding(JavaBlas.INSTANCE, new Status(mode, "java", null, null, 0, "the bundled OpenBLAS did not load: " + e));
        }
        GuardedBlas g = new GuardedBlas(nb, JavaBlas.INSTANCE, st.maxCallBytes());
        String test = g.selfTest();                                      // odd shapes, both transposes, against Java at 1e-12
        String lib = nb instanceof NativeBlas n ? n.library() : nb.name();
        String version = nb instanceof NativeBlas n ? n.version() : null;
        if (test != null) {
            return new Binding(JavaBlas.INSTANCE, new Status(mode, "java", null, version, 0, "self-test failed: " + test));
        }
        int threads = nb instanceof NativeBlas ? safeThreads() : 1;
        return new Binding(g, new Status(mode, "openblas", lib, version, threads, null), g);
    }

    private static int safeThreads() {
        try {
            return NativeBlas.threads();
        } catch (RuntimeException | LinkageError e) {
            return 0;
        }
    }

    /** What an engine bound: the linear algebra (guarded OpenBLAS, or Java) and its status in words. */
    public record Choice(LinearAlgebra la, Status status) {}

    /**
     * The linear algebra of one engine instance (ENGINE_SPEC 8.4, 17.1: JavaCPP and OpenBLAS are the host's, one copy per JVM, behind a guard that
     * falls back to Java, also where a host provides none; no static binding: the choice is the instance's): {@code java} true (the engine's option that forces the exact path)
     * is Java; otherwise the host's OpenBLAS unpacked under {@code nativeDir} (the engine's work folder, when the host has not unpacked it already) behind {@link GuardedBlas} when it
     * loads and passes its self-test, else Java with the reason. Never throws. What is process-wide, and why: a JNI library is loaded once
     * per JVM, and JavaCPP 1.5 reads its unpack folder and its native-memory check only from JVM system properties at its first load (it
     * has no other API): the first load sets {@code org.bytedeco.javacpp.cachedir} (the first instance's work folder, so nothing is
     * written under the user's home) and {@code org.bytedeco.javacpp.maxPhysicalBytes} 0 (its resident-memory check would count the
     * server's heap), each only when absent; nothing else (no {@code maxBytes}: the engine hands JavaCPP Java arrays, never its pointers).
     */
    public static Choice choose(boolean java, Path nativeDir) {
        Settings st = new Settings(java ? Mode.JAVA : Mode.AUTO, java ? null : nativeDir, 256L << 20, 0L);
        return choose(st, () -> NativeBlas.load(st.cacheDir(), st.maxNativeBytes()));
    }

    /** {@link #choose(boolean, Path)} with the native implementation from {@code loader} (a test hands in one that fails). */
    static Choice choose(Settings st, Supplier<LinearAlgebra> loader) {
        Binding b = select(st, loader);
        return new Choice(b.la(), b.status());
    }
}
