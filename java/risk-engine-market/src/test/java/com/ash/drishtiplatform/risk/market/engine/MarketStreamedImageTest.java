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

import static com.ash.drishtiplatform.risk.market.engine.MarketBookReservationTest.ask;
import static com.ash.drishtiplatform.risk.market.engine.MarketBookReservationTest.given;
import static com.ash.drishtiplatform.risk.market.engine.MarketBookReservationTest.variation;
import static org.assertj.core.api.Assertions.assertThat;

import com.ash.drishtiplatform.api.engine.Answer;
import com.ash.drishtiplatform.api.engine.Table;
import com.ash.drishtiplatform.api.engine.host.ImageFile;
import com.ash.drishtiplatform.api.engine.tck.Cases;
import com.ash.drishtiplatform.api.engine.tck.KitHost;
import com.ash.drishtiplatform.api.engine.tck.RachanaEl;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * The kept images an engine ask writes (the USD book and the EUR book of 2,000 positions by 509 scenarios), through KitHost, are the
 * images the heap build wrote: their SHA-256 (the HEAD part's write time, bytes 168 to 175, set to zero: the engine clock is the system's
 * here) is the sum recorded on the heap build ({@code golden-e2e.sha256}), and the answers read from them are the same. Run with
 * {@code -Dv2.record=<file>} to write the sums instead of checking them (what the base build did).
 */
class MarketStreamedImageTest {

    @TempDir
    Path work;

    @Test
    void theImagesOfTheUsdAndTheConvertedBookAreTheHeapBuildsImages() throws Exception {
        KitHost host = new KitHost(KitHost.of(MarketRiskEngine.class), work, new RachanaEl());
        Cases.Case c = given(host, "mapped", 2_000, null);
        List<String> lines = new ArrayList<>();
        try (KitHost.Opened o = host.open(c, variation(768L << 20))) {
            for (String ccy : List.of("USD", "EUR")) {
                Answer a = ask(host, o, c, ccy, 0, o.control());
                Table t = a.table("headline");
                assertThat(t.rows()).isPositive();
                lines.add("answer " + ccy + " " + sha(headline(t).getBytes(java.nio.charset.StandardCharsets.UTF_8)));
            }
        }
        List<Path> images;
        try (Stream<Path> s = Files.walk(work)) {
            images = s.filter(p -> p.getFileName().toString().endsWith(".kept")).toList();
        }
        assertThat(images).hasSize(2);
        if (System.getProperty("v2.keep") != null) {
            Files.createDirectories(Path.of(System.getProperty("v2.keep")));
            for (Path f : images) {
                Files.copy(f, Path.of(System.getProperty("v2.keep")).resolve(String.valueOf(ImageFile.readHeader(f).get("name")).replace('|', '_') + ".kept"),
                        java.nio.file.StandardCopyOption.REPLACE_EXISTING);
            }
        }
        for (Path f : images) {
            String name = String.valueOf(ImageFile.readHeader(f).get("name"));
            lines.add("image " + name + " " + Files.size(f) + " " + imageSha(f));
        }
        lines.sort(null);
        String record = System.getProperty("v2.record");
        if (record != null) {
            Files.write(Path.of(record), lines);
            return;
        }
        List<String> golden;
        try (var in = getClass().getResourceAsStream("/v2/golden-e2e.sha256")) {
            golden = new String(in.readAllBytes(), java.nio.charset.StandardCharsets.UTF_8).lines().filter(l -> !l.isBlank()).sorted().toList();
        }
        assertThat(lines).as("what the engine kept and answered, against the heap build's").isEqualTo(golden);
    }

    /** The headline table's values, row by row, as text. */
    private static String headline(Table t) {
        StringBuilder b = new StringBuilder();
        for (int r = 0; r < t.rows(); r++) {
            for (String col : t.columns().names()) {
                b.append(col).append('=').append(t.value(col, r)).append(';');
            }
            b.append('\n');
        }
        return b.toString();
    }

    /**
     * The SHA-256 of the image's parts (each part's name, length and bytes in order), with the HEAD part's write time (bytes 168 to 175)
     * set to zero. The header is left out: it names the descriptor's hash, which a change of the engine's API level changes.
     */
    static String imageSha(Path f) throws Exception {
        byte[] all = Files.readAllBytes(f);
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> parts = (List<Map<String, Object>>) ImageFile.readHeader(f).get("parts");
        MessageDigest d = MessageDigest.getInstance("SHA-256");
        for (Map<String, Object> p : parts) {
            int at = ((Number) p.get("offset")).intValue();
            int len = ((Number) p.get("length")).intValue();
            if ("HEAD".equals(p.get("name"))) {
                for (int i = 168; i < 176; i++) {
                    all[at + i] = 0;
                }
            }
            d.update((p.get("name") + ":" + len + ":").getBytes(java.nio.charset.StandardCharsets.UTF_8));
            d.update(all, at, len);
        }
        return HexFormat.of().formatHex(d.digest());
    }

    static String sha(byte[] b) throws Exception {
        return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(b));
    }
}
