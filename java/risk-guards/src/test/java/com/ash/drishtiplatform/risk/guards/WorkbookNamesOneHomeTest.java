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
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;

/**
 * One way to name a figure of the workbook (ENGINE_SPEC 8.3 rule 5): the defined names {@code OUT_<OUTPUT>_<COLUMN>} and
 * {@code KEY_<OUTPUT>_<KEYCOLUMN>} are built by the engine API's {@code Cell} and defined by {@code AnswerBook.named} only. No other source
 * writes a {@code "OUT_} or {@code "KEY_} literal or calls {@code wb.name(}.
 */
class WorkbookNamesOneHomeTest {

    @Test
    void onlyAnswerBookDefinesTheNames() throws Exception {
        List<String> out = new ArrayList<>();
        try (Stream<Path> modules = Files.list(Repo.JAVA)) {
            for (Path m : modules.filter(p -> Files.isDirectory(p.resolve("src/main"))).sorted().toList()) {
                for (Path p : Repo.files(m.resolve("src/main"), ".java")) {
                    if (p.getFileName().toString().equals("AnswerBook.java")) {
                        continue;
                    }
                    String text = Repo.read(p);
                    if (text.contains("\"OUT_") || text.contains("\"KEY_") || text.contains("wb.name(")) {
                        out.add(Repo.rel(p));
                    }
                }
            }
        }
        assertEquals(List.of(), out, "sources that name a workbook figure or define a name outside AnswerBook");
    }
}
