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
package com.ash.drishtiplatform.quant;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.OutputStreamWriter;
import java.io.Writer;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.lang.reflect.RecordComponent;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.function.Supplier;
import java.util.zip.GZIPInputStream;
import java.util.zip.GZIPOutputStream;

/**
 * The golden-vector recorder of Drishti Quant (M5, R0). A case is an id, the methods it calls ({@code Class.method}, nested classes
 * dotted) and a supplier of one output object. Every output is flattened to a line of
 * {@code <case-id> TAB <methods> TAB <values>}: values are {@code d:<16 hex of Double.doubleToRawLongBits>}, {@code f:<8 hex>},
 * {@code i:<int or long>}, {@code b:0|1}, {@code s:<text>}; arrays, collections and maps (by key) are flattened, a record contributes its
 * components in declaration order, any other object its instance fields in declaration order. A case that throws records
 * {@code s:!<exception class>: <message>}.
 *
 * <p>With {@code -Dquant.golden.record=true} the file is written (from code that has not been moved); otherwise the run compares with it.
 * The inputs are {@code new SplittableRandom(20261214L)} only: nothing else is random, nothing depends on the clock.
 */
final class GoldenSupport {

    /** One golden case. */
    record Case(String id, List<String> methods, Supplier<Object> out) {}

    private GoldenSupport() {}

    static Case c(String id, String methods, Supplier<Object> out) {
        return new Case(id, List.of(methods.split(" ")), out);
    }

    // ---- flatten -----------------------------------------------------------------------------------------------------------------

    static String flatten(Object o) {
        List<String> out = new ArrayList<>();
        walk(o, out, new IdentityHashMap<>(), 0);
        return String.join(",", out);
    }

    private static String clean(String s) {
        return s.replace("\\", "\\\\").replace("\t", "\\t").replace("\n", "\\n").replace("\r", "\\r").replace(",", "\\c");
    }

    private static void walk(Object o, List<String> out, IdentityHashMap<Object, Boolean> seen, int depth) {
        if (o == null) {
            out.add("s:null");
        } else if (o instanceof Double d) {
            out.add("d:" + String.format("%016x", Double.doubleToRawLongBits(d)));
        } else if (o instanceof Float f) {
            out.add("f:" + String.format("%08x", Float.floatToRawIntBits(f)));
        } else if (o instanceof Integer || o instanceof Long || o instanceof Short || o instanceof Byte) {
            out.add("i:" + o);
        } else if (o instanceof Boolean b) {
            out.add("b:" + (b ? 1 : 0));
        } else if (o instanceof CharSequence || o instanceof Character || o instanceof Enum<?> || o instanceof java.time.temporal.TemporalAccessor
                || o instanceof Path) {
            out.add("s:" + clean(o instanceof Enum<?> e ? e.name() : o.toString()));
        } else if (o.getClass().isArray()) {
            int n = java.lang.reflect.Array.getLength(o);
            for (int i = 0; i < n; i++) {
                walk(java.lang.reflect.Array.get(o, i), out, seen, depth + 1);
            }
        } else if (o instanceof Optional<?> op) {
            walk(op.orElse(null), out, seen, depth + 1);
        } else if (o instanceof Map<?, ?> m) {
            TreeMap<String, Object> sorted = new TreeMap<>();
            m.forEach((k, v) -> sorted.put(String.valueOf(k), v));
            sorted.forEach((k, v) -> {
                out.add("s:" + clean(k));
                walk(v, out, seen, depth + 1);
            });
        } else if (o instanceof Collection<?> col) {
            boolean unordered = o instanceof java.util.Set<?> && !(o instanceof java.util.SequencedCollection<?>);
            if (unordered) {
                new TreeSet<String>(col.stream().map(String::valueOf).toList()).forEach(s -> out.add("s:" + clean(s)));
            } else {
                for (Object x : col) {
                    walk(x, out, seen, depth + 1);
                }
            }
        } else if (depth > 14 || seen.containsKey(o)) {
            out.add("s:~" + o.getClass().getSimpleName());
        } else if (o instanceof java.util.function.Function<?, ?> || o instanceof Runnable || o instanceof Supplier<?>) {
            out.add("s:~fn");
        } else if (o.getClass().isRecord()) {
            seen.put(o, true);
            try {
                for (RecordComponent rc : o.getClass().getRecordComponents()) {
                    Method acc = rc.getAccessor();
                    acc.setAccessible(true);
                    walk(acc.invoke(o), out, seen, depth + 1);
                }
            } catch (ReflectiveOperationException e) {
                throw new IllegalStateException(e);
            }
            seen.remove(o);
        } else {
            seen.put(o, true);
            try {
                for (Field f : o.getClass().getDeclaredFields()) {
                    if (Modifier.isStatic(f.getModifiers()) || f.isSynthetic()) {
                        continue;
                    }
                    f.setAccessible(true);
                    walk(f.get(o), out, seen, depth + 1);
                }
            } catch (ReflectiveOperationException e) {
                throw new IllegalStateException(e);
            }
            seen.remove(o);
        }
    }

    /**
     * The goldens were recorded when the refusals were plain argument errors carrying the platform's DRS- code. Quant throws its own
     * neutral {@code QuantException} (no code: the code table is the host's, risk-kernel {@code QuantCodes}); this class gives the
     * recorded exception class back and renders the text without a code, and {@link #withoutCode} drops the code from a recorded line, so
     * the two meet. The codes themselves are proven in risk-ccr ({@code QuantRefusalsReplayTest}) through the real table, against
     * vectors recorded on the unmoved code.
     */
    static String className(Throwable e) {
        return e instanceof com.ash.drishtiplatform.quant.QuantException ? "java.lang.IllegalArgumentException" : e.getClass().getName();
    }

    static String message(Throwable e) {
        return e.getMessage();
    }

    private static final java.util.regex.Pattern CODE = java.util.regex.Pattern.compile("DRS-\\d{4} ");

    /** A recorded line with its platform codes dropped (the recorded refusal text starts with "DRS-nnnn "). */
    static String withoutCode(String line) {
        return CODE.matcher(line).replaceAll("");
    }

    static String line(Case c) {
        String v;
        try {
            v = flatten(c.out().get());
        } catch (Exception | StackOverflowError e) {
            v = "s:!" + className(e) + ": " + clean(String.valueOf(message(e)));
        }
        return c.id() + "\t" + String.join("+", c.methods()) + "\t" + v;
    }

    // ---- record, replay, coverage --------------------------------------------------------------------------------------------------

    /** The golden file: always in the risk-quant module's test resources (this module's sibling before the move, itself after it). */
    static Path golden(String name) {
        return Path.of(System.getProperty("user.dir")).resolveSibling("risk-quant").resolve("src/test/resources/golden").resolve(name);
    }

    static List<String> lines(List<Case> cases) {
        List<String> out = new ArrayList<>();
        for (Case c : cases) {
            out.add(line(c));
        }
        return out;
    }

    static void record(String name, List<Case> cases) throws IOException {
        Path p = golden(name);
        Files.createDirectories(p.getParent());
        try (Writer w = new OutputStreamWriter(new GZIPOutputStream(Files.newOutputStream(p)), StandardCharsets.UTF_8)) {
            for (String l : lines(cases)) {
                w.write(l);
                w.write('\n');
            }
        }
    }

    static List<String> read(String name) throws IOException {
        List<String> out = new ArrayList<>();
        try (BufferedReader r = new BufferedReader(new InputStreamReader(new GZIPInputStream(Files.newInputStream(golden(name))), StandardCharsets.UTF_8))) {
            for (String l; (l = r.readLine()) != null;) {
                out.add(l);
            }
        }
        return out;
    }

    /** Every public method (non-accessor, non-synthetic) of the classes and their public nested types, as {@code Outer.Inner.method}. */
    static java.util.Set<String> publicMethods(List<Class<?>> classes) {
        java.util.Set<String> out = new TreeSet<>();
        for (Class<?> k : classes) {
            collect(k, out);
        }
        return out;
    }

    private static void collect(Class<?> k, java.util.Set<String> out) {
        List<String> comps = new ArrayList<>();
        if (k.isRecord()) {
            for (RecordComponent rc : k.getRecordComponents()) {
                comps.add(rc.getName());
            }
        }
        for (Method m : k.getDeclaredMethods()) {
            if (!Modifier.isPublic(m.getModifiers()) || m.isSynthetic() || m.isBridge()) {
                continue;
            }
            String n = m.getName();
            if (Set.of("equals", "hashCode", "toString", "values", "valueOf").contains(n)
                    || comps.contains(n) && m.getParameterCount() == 0) {
                continue;
            }
            out.add(chain(k) + "." + n);
        }
        for (Class<?> nested : k.getDeclaredClasses()) {
            if (Modifier.isPublic(nested.getModifiers())) {
                collect(nested, out);
            }
        }
    }

    private static String chain(Class<?> k) {
        return k.getEnclosingClass() == null ? k.getSimpleName() : chain(k.getEnclosingClass()) + "." + k.getSimpleName();
    }

    private static final class Set {
        static java.util.Set<String> of(String... a) {
            return new java.util.HashSet<>(Arrays.asList(a));
        }
    }

    /** The methods named by the cases of a recorded file (column 2 of each line, joined by +). */
    static java.util.Set<String> namedIn(String name) throws IOException {
        java.util.Set<String> out = new TreeSet<>();
        for (String l : read(name)) {
            out.addAll(Arrays.asList(l.split("\t")[1].split("\\+")));
        }
        return out;
    }

    /** The methods no case names. */
    static List<String> uncovered(List<Class<?>> classes, List<Case> cases, String... moreFiles) throws IOException {
        java.util.Set<String> named = new TreeSet<>();
        for (String f : moreFiles) {
            named.addAll(namedIn(f));
        }
        for (Case c : cases) {
            named.addAll(c.methods());
        }
        List<String> gap = new ArrayList<>();
        for (String m : publicMethods(classes)) {
            if (!named.contains(m)) {
                gap.add(m);
            }
        }
        return gap;
    }
}
