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
import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;
import java.util.function.Supplier;

/**
 * The process's one {@link LinearAlgebra}, chosen once at start from {@code drishti.native.blas.mode} (HIGH_PERFORMANCE_NATIVE.md
 * section 6.3):
 *
 * <ul>
 *   <li>{@code auto} (the default): the bundled OpenBLAS when it loads and passes its check; else Java, <b>loudly</b>: the status is
 *       {@code DEGRADED} with the reason, the server logs a warning banner, raises an alert and shows a notice to administrators;
 *   <li>{@code java}: Java only, chosen: nothing native is loaded and nothing warns.
 * </ul>
 *
 * <p>Nothing about BLAS ever stops the server (the product owner, 2026-11-03): an unknown mode is read as {@code auto} and said in the
 * status; a platform with no bundled build (anything but 64-bit Linux or Windows on x86-64) is not even tried.
 *
 * <p>Results do not depend on the choice beyond the parity bound (relative 1e-12; the Java kernels of the sums are exact against the
 * code before BLAS). The server binds at start ({@link #bind}); anything that asks first ({@link #get}, a tool, a test) binds from the
 * system properties {@code drishti.native.blas.mode} and {@code drishti.native.cache-dir} (or {@code DRISHTI_NATIVE_BLAS_MODE},
 * {@code DRISHTI_NATIVE_CACHE_DIR}; else {@code <drishti.data.dir>/native-cache}).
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

        /** From the system properties and the environment, with the defaults (a tool, a test, anything before the server binds). */
        public static Settings fromSystem() {
            Mode mode = Mode.of(setting("drishti.native.blas.mode", "DRISHTI_NATIVE_BLAS_MODE"));
            // the unpacking folder is named only where a native library may be unpacked: Java mode needs no folder (and no launch root)
            return new Settings(mode, mode == Mode.JAVA ? null : defaultCacheDir(),
                    mb(setting("drishti.native.blas.max-call-mb", "DRISHTI_NATIVE_BLAS_MAX_CALL_MB"), 256),
                    mb(setting("drishti.native.max-bytes-mb", "DRISHTI_NATIVE_MAX_BYTES_MB"), 1024));
        }

        private static long mb(String v, long dflt) {
            try {
                return (v == null || v.isBlank() ? dflt : Long.parseLong(v.trim())) << 20;
            } catch (NumberFormatException e) {
                return dflt << 20;
            }
        }
    }

    /** What was bound: the implementation, the status at binding, and the guard (null on Java). */
    record Binding(LinearAlgebra la, Status status, GuardedBlas guard) {

        Binding(LinearAlgebra la, Status status) {
            this(la, status, null);
        }

        /**
         * The status now: an administrator's choice of Java shows as {@code java (chosen by admin: ...)} (a notice, not degraded); a tripped
         * breaker turns a native binding into Java with the reason (degraded).
         */
        Status now() {
            String a = adminJava;
            if (a != null) {
                return new Status(Mode.JAVA, "java", null, status.version(), 0, "chosen by admin: " + a);
            }
            String t = guard == null ? null : guard.tripped();
            return t == null ? status : new Status(status.mode(), "java", null, status.version(), 0, "OpenBLAS switched off for this run: " + t);
        }
    }

    private static volatile Binding bound;
    private static volatile Settings settings;
    private static volatile String adminJava;
    private static final List<Consumer<String>> TRIP_LISTENERS = new java.util.concurrent.CopyOnWriteArrayList<>();
    private static ScheduledExecutorService canaries;

    private Blas() {}

    private static volatile String clusterJava;

    /**
     * The linear algebra for sums whose results members of a cluster combine or compare (MultiSums: a cube's cells, many scopes): this
     * process's binding, unless the cluster agreed on Java ({@link #clusterOnJava}) because a member runs on Java; then Java everywhere, so
     * every member gives the same bits (HIGH_PERFORMANCE_NATIVE.md section 6.6).
     */
    public static LinearAlgebra forClusterSums() {
        return clusterJava != null ? JavaBlas.INSTANCE : get();
    }

    /** The cluster's agreement: a reason (a member on Java) makes {@link #forClusterSums} Java on this member; null lifts it. */
    public static void clusterOnJava(String reason) {
        clusterJava = reason;
    }

    /** Why the cluster sums on Java, or null. */
    public static String clusterJava() {
        return clusterJava;
    }

    /** The bound implementation (binding from the system properties if nothing bound yet). */
    public static LinearAlgebra get() {
        Binding b = bound;
        LinearAlgebra la = b != null ? b.la() : bindDefault().la();
        return adminJava != null ? JavaBlas.INSTANCE : la;
    }

    /**
     * An administrator switches to the pure-Java path, live (Admin -> Engines, Linear algebra: OpenBLAS off; {@code drishti.py server blas
     * java}): every call from now on runs on Java; the status says {@code java (chosen by admin: <reason>)}, a notice, not a fallback. The
     * library stays loaded (a JNI library cannot be unloaded) and is simply not called.
     */
    public static synchronized void switchToJava(String reason) {
        adminJava = reason == null || reason.isBlank() ? "switched off" : reason;
    }

    /**
     * An administrator switches back to OpenBLAS, live: the self-test runs first against Java (on a binding that never loaded it, it is loaded
     * now); null when OpenBLAS serves again, else why not, in words (the Java path stays).
     */
    public static synchronized String switchToNative() {
        Settings st = settings != null ? settings : Settings.fromSystem();
        if (st.mode() == Mode.JAVA) {
            return "drishti.native.blas.mode is java in the configuration: set it to auto (and restart) to use OpenBLAS";
        }
        Binding b = bound;
        if (b != null && b.guard() != null) {
            String r = b.guard().retest();
            if (r != null) {
                return "OpenBLAS failed its self-test against Java (" + r + "); the pure-Java path stays";
            }
            adminJava = null;
            return null;
        }
        Binding n = select(new Settings(Mode.AUTO, st.cacheDir() != null ? st.cacheDir() : defaultCacheDir(), st.maxCallBytes(), st.maxNativeBytes()));
        if (n.guard() == null) {
            return "OpenBLAS cannot be used here (" + n.status().reason() + "); the pure-Java path stays";
        }
        TRIP_LISTENERS.forEach(n.guard()::onTrip);
        bound = n;
        adminJava = null;
        return null;
    }

    /** Replaces the binding and clears an administrator's choice; the binding before (tests only, restored after). */
    static synchronized Binding swapForTest(Binding b, Settings st) {
        Binding old = bound;
        bound = b;
        settings = st;
        adminJava = null;
        return old;
    }

    /** The administrator's reason for the Java path, or null. */
    public static String adminJava() {
        return adminJava;
    }

    /** What is bound now (binding from the system properties if nothing bound yet); a tripped breaker shows here at once. */
    public static Status status() {
        Binding b = bound;
        return (b != null ? b : bindDefault()).now();
    }

    /**
     * Binds once for the process. A second call with the same mode returns the same status; with another it keeps the first binding (said
     * in the returned status's reason), because a JNI library cannot be swapped and every sum must use one path. Never throws: whatever
     * fails, Java serves (and the status says why).
     */
    public static synchronized Status bind(Settings settings) {
        if (bound != null) {
            Status s = bound.now();
            if (s.mode() == settings.mode()) {
                return s;
            }
            return new Status(s.mode(), s.implementation(), s.library(), s.version(), s.threads(),
                    "already bound in mode " + s.mode().text() + " before " + settings.mode().text() + " was asked; restart to change it");
        }
        Blas.settings = settings;
        Binding b = adminJava != null && settings.mode() == Mode.AUTO                // switched off by an administrator: not even loaded
                ? new Binding(JavaBlas.INSTANCE, new Status(settings.mode(), "java", null, null, 0, "not loaded: switched off by an administrator"))
                : select(settings);
        bound = b;
        return b.now();
    }

    /**
     * Told once, with the reason, if the native path is switched off during the run (a failed call, a divergence, a failed scheduled
     * self-test): the server logs the banner, raises the alert and marks health DEGRADED. Nothing happens on a Java binding.
     */
    public static void onTrip(Consumer<String> listener) {
        TRIP_LISTENERS.add(listener);
        Binding b = bound;
        if (b != null && b.guard() != null) {
            b.guard().onTrip(listener);
        }
    }

    /**
     * Re-runs the self-test every {@code interval} on a daemon thread ({@code drishti.native.blas.canary-interval}; zero or negative: never).
     * A failure trips the breaker. Once per process.
     */
    public static synchronized void scheduleCanary(Duration interval) {
        if (interval == null || interval.isZero() || interval.isNegative() || canaries != null) {
            return;
        }
        canaries = Executors.newSingleThreadScheduledExecutor(r -> {
            Thread t = new Thread(r, "drishti-blas-canary");
            t.setDaemon(true);
            return t;
        });
        long ms = interval.toMillis();
        canaries.scheduleWithFixedDelay(() -> {
            Binding now = bound;                                          // the binding of the moment (an administrator may have switched)
            if (now != null && now.guard() != null && adminJava == null) {
                now.guard().selfTest();
            }
        }, ms, ms, TimeUnit.MILLISECONDS);
    }

    private static synchronized Binding bindDefault() {
        if (bound == null) {
            bound = select(Settings.fromSystem());
        }
        return bound;
    }

    /** {@code drishti.native.cache-dir}, else {@code <drishti.data.dir>/native-cache} (never a hidden folder in the home). */
    public static Path defaultCacheDir() {
        String c = setting("drishti.native.cache-dir", "DRISHTI_NATIVE_CACHE_DIR");
        if (c != null && !c.isBlank()) {
            return Path.of(c.strip()).toAbsolutePath().normalize();
        }
        // the engine has no host data folder: the JVM's temporary folder (a host sets drishti.native.cache-dir to its own)
        return Path.of(System.getProperty("java.io.tmpdir"), "drishti-risk-native-cache").toAbsolutePath().normalize();
    }

    private static String setting(String property, String env) {
        String p = System.getProperty(property);
        return p != null ? p : System.getenv(env);
    }

    /** The choice of {@link #bind}, without binding (tests ask it for each mode). */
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

    /** The bundled OpenBLAS for a test, or null where it cannot load (the test then skips its native half). */
    public static LinearAlgebra nativeOrNull() {
        try {
            return NativeBlas.load(defaultCacheDir());
        } catch (BlasUnavailableException e) {
            return null;
        }
    }
}
