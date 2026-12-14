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
package com.ash.drishtiplatform.risk.guards;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.TreeSet;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.junit.jupiter.api.Test;

/**
 * Drishti Quant ({@code risk-quant}, package {@code com.ash.drishtiplatform.quant}) is the one home of finance formulas and a library tier,
 * not a line of business (docs/quant/README.md): it depends on Drishti Math and the JDK only; it never prices (Drishti is not a valuation
 * engine); and no engine module keeps a second copy of one of its classes (one way per job).
 */
class QuantTierTest {

    private static final Path QUANT = Repo.JAVA.resolve("risk-quant");

    /** The tier's pom names exactly one dependency outside its tests: Drishti Math (provided: the host's library). */
    @Test
    void theTierDependsOnDrishtiMathOnly() {
        String pom = Repo.read(QUANT.resolve("pom.xml")).replaceAll("(?s)<!--.*?-->", "").replaceAll("(?s)<parent>.*?</parent>", "");
        Matcher m = Pattern.compile("<dependency>(.*?)</dependency>", Pattern.DOTALL).matcher(pom);
        List<String> main = new ArrayList<>();
        while (m.find()) {
            String d = m.group(1);
            if (!d.contains("<scope>test</scope>")) {
                Matcher a = Pattern.compile("<artifactId>([^<]+)</artifactId>").matcher(d);
                a.find();
                main.add(a.group(1));
            }
        }
        assertEquals(List.of("math-core"), main, "risk-quant/pom.xml: non-test dependencies");
    }

    /** Every import of the tier's sources is the JDK, the tier itself or Drishti Math. */
    @Test
    void theTierImportsTheJdkItselfAndDrishtiMathOnly() {
        List<String> bad = new ArrayList<>();
        Pattern imp = Pattern.compile("(?m)^import (static )?([\\w.]+)");
        for (Path p : Repo.files(QUANT.resolve("src/main"), ".java")) {
            Matcher m = imp.matcher(Repo.read(p));
            while (m.find()) {
                String n = m.group(2);
                if (!(n.startsWith("java.") || n.startsWith("com.ash.drishtiplatform.quant.") || n.startsWith("com.ash.drishtiplatform.math."))) {
                    bad.add(Repo.rel(p) + " imports " + n);
                }
            }
        }
        assertEquals(List.of(), bad);
    }

    /**
     * The import check cannot be bypassed by a fully qualified name in the body, and the tier names no platform code: a refusal is a
     * neutral {@code QuantException.Reason}; the DRS- code table is the host's (risk-kernel {@code QuantCodes}).
     */
    @Test
    void theTierNamesNoForeignPackageInlineAndNoPlatformCode() {
        Pattern foreign = Pattern.compile("com\\.ash\\.drishtiplatform\\.(?!quant\\b|math\\b)\\w+");
        Pattern code = Pattern.compile("DRS-");
        List<String> bad = new ArrayList<>();
        for (Path p : Repo.files(QUANT.resolve("src/main"), ".java")) {
            String text = Repo.read(p);
            Matcher f = foreign.matcher(text);
            while (f.find()) {
                bad.add(Repo.rel(p) + " names " + f.group());
            }
            if (code.matcher(text).find()) {
                bad.add(Repo.rel(p) + " names a DRS- code");
            }
        }
        assertEquals(List.of(), bad);
    }

    /** No public name of the tier is a pricer, a payoff, a Greek, a curve bootstrap or an instrument: Drishti prices nothing. */
    @Test
    void noPublicNameOfTheTierPrices() {
        Pattern banned = Pattern.compile("price|pricer|pricing|payoff|greeks|quantlib|bootstrap|instrument", Pattern.CASE_INSENSITIVE);
        Pattern head = Pattern.compile("(?m)^\\s*public [^=;{(]*");
        List<String> bad = new ArrayList<>();
        for (Path p : Repo.files(QUANT.resolve("src/main"), ".java")) {
            Matcher m = head.matcher(Repo.read(p));
            while (m.find()) {
                if (banned.matcher(m.group()).find()) {
                    bad.add(Repo.rel(p) + ": " + m.group().strip());
                }
            }
        }
        assertEquals(List.of(), bad);
    }

    /** No class of risk-market, risk-ccr or risk-kernel (or an engine) has the simple name of a class of the tier: one copy, in the tier. */
    @Test
    void noEngineModuleHoldsASecondCopyOfAQuantClass() {
        Set<String> quant = new TreeSet<>();
        for (Path p : Repo.files(QUANT.resolve("src/main"), ".java")) {
            String n = p.getFileName().toString();
            if (!n.equals("package-info.java")) {
                quant.add(n.toLowerCase(Locale.ROOT));
            }
        }
        List<String> bad = new ArrayList<>();
        for (String module : List.of("risk-kernel", "risk-market", "risk-ccr", "risk-liquidity", "risk-climate", "risk-engine-market", "risk-engine-ccr",
                "risk-engine-liquidity", "risk-engine-climate")) {
            Path dir = Repo.JAVA.resolve(module).resolve("src/main");
            if (!Files.isDirectory(dir)) {
                continue;
            }
            for (Path p : Repo.files(dir, ".java")) {
                if (quant.contains(p.getFileName().toString().toLowerCase(Locale.ROOT))) {
                    bad.add(Repo.rel(p) + " has the name of a Drishti Quant class");
                }
            }
        }
        assertEquals(List.of(), bad);
    }
}
