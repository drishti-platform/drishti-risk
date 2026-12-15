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
package com.ash.drishtiplatform.risk.market.engine;

import static org.assertj.core.api.Assertions.assertThat;

import com.ash.drishtiplatform.api.engine.host.ImageFile;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * A kept book built by streaming (its rows in the host's scratch, the lane's way) is the image the heap build wrote: for each golden case
 * (the permuted and the sorted arrival, cell columns, FX totals, the converted book, special values, single-trade positions, and a
 * book whose rows cross the scratch's pieces) the image's SHA-256 is the sum recorded on the heap build before the streamed build existed
 * ({@code v2/golden-images.sha256}); the heap build still gives the same bytes. A difference names the first differing part and offset.
 */
class StreamedBuildGoldenTest {

    @TempDir
    Path dir;

    private static Map<String, String> golden() throws Exception {
        Map<String, String> m = new java.util.LinkedHashMap<>();
        try (var in = StreamedBuildGoldenTest.class.getResourceAsStream("/v2/golden-images.sha256")) {
            for (String l : new String(in.readAllBytes(), java.nio.charset.StandardCharsets.UTF_8).split("\n")) {
                String[] f = l.trim().split(" ");
                if (f.length == 3) {
                    m.put(f[2], f[0] + " " + f[1]);
                }
            }
        }
        return m;
    }

    @Test
    void everyCaseBuiltByStreamingIsTheRecordedImage() throws Exception {
        Map<String, String> golden = golden();
        assertThat(golden).hasSize(GoldenCases.ALL.size());
        for (GoldenCases.Spec s : GoldenCases.ALL) {
            Path scratch = GoldenCases.image(s, Files.createDirectories(dir.resolve("scratch")), GoldenCases.SCRATCH);
            check(s, scratch, golden.get(s.id()), "streamed");
            Path heap = GoldenCases.image(s, Files.createDirectories(dir.resolve("heap")), GoldenCases.HEAP);
            check(s, heap, golden.get(s.id()), "heap");
            assertThat(Files.mismatch(scratch, heap)).as("%s: the streamed and the heap image", s.id()).isEqualTo(-1L);
        }
        try (Stream<Path> files = Files.walk(dir)) {
            assertThat(files.filter(p -> p.getFileName().toString().endsWith(".part"))).as("no part or scratch file is left").isEmpty();
        }
    }

    private void check(GoldenCases.Spec s, Path file, String want, String how) throws Exception {
        String got = GoldenCases.sha256(file) + " " + Files.size(file);
        if (!got.equals(want)) {
            Path heap = GoldenCases.image(s, Files.createDirectories(dir.resolve("diff-" + how)), GoldenCases.HEAP);
            long at = Files.mismatch(file, heap);
            throw new AssertionError(s.id() + " (" + how + "): " + got + " is not the recorded " + want + "; against this build's heap image the first difference is at byte "
                    + at + " " + partAt(file, at));
        }
    }

    @SuppressWarnings("unchecked")
    private static String partAt(Path file, long at) throws Exception {
        for (Map<String, Object> p : (List<Map<String, Object>>) ImageFile.readHeader(file).get("parts")) {
            long from = ((Number) p.get("offset")).longValue();
            if (at >= from && at < from + ((Number) p.get("length")).longValue()) {
                return "in part " + p.get("name") + " at offset " + (at - from);
            }
        }
        return "outside the parts";
    }
}
