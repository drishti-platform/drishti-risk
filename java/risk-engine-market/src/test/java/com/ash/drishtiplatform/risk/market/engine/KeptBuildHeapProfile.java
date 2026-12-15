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

import static com.ash.drishtiplatform.risk.market.engine.MarketBookReservationTest.SCENARIOS;
import static com.ash.drishtiplatform.risk.market.engine.MarketBookReservationTest.ask;
import static com.ash.drishtiplatform.risk.market.engine.MarketBookReservationTest.given;
import static com.ash.drishtiplatform.risk.market.engine.MarketBookReservationTest.variation;

import com.ash.drishtiplatform.api.engine.tck.Cases;
import com.ash.drishtiplatform.api.engine.tck.KitHost;
import com.ash.drishtiplatform.api.engine.tck.RachanaEl;
import java.lang.management.ManagementFactory;
import java.lang.management.MemoryPoolMXBean;
import java.lang.management.MemoryType;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * What one kept book's build holds on the heap, by rows (the measure behind the build's reservation): the heap pools' peak during a first
 * ask of {@code n} rows by 509 scenarios, less what the test itself held before, less the vector store's whole chunks. Writes
 * {@code $V2_OUT/s0.json} (default {@code ~/drishti-bench-scratch/v2}).
 */
@Tag("load")
class KeptBuildHeapProfile {

    static final long MB = 1L << 20;
    @TempDir
    Path work;

    @Test
    void bytesPerRowOfAKeptBuild() throws Exception {
        List<String> out = new ArrayList<>();
        long[] ns = {2_500, 5_000, 10_000};
        double[] over = new double[ns.length];
        for (int k = 0; k < ns.length; k++) {
            int n = (int) ns[k];
            KitHost host = new KitHost(KitHost.of(MarketRiskEngine.class), work.resolve("n" + n), new RachanaEl());
            Cases.Case c = given(host, "mapped", n, null);
            try (KitHost.Opened o = host.open(c, variation(768 * MB))) {
                System.gc();
                for (MemoryPoolMXBean p : ManagementFactory.getMemoryPoolMXBeans()) {
                    p.resetPeakUsage();
                }
                long before = used();
                long[] live = {0};
                boolean[] run = {true};
                Thread sampler = new Thread(() -> {                    // the live heap at its peak: a collection before each reading (the inputs' boxed values are garbage)
                    while (run[0]) {
                        System.gc();
                        live[0] = Math.max(live[0], used());
                        try {
                            Thread.sleep(150);
                        } catch (InterruptedException e) {
                            return;
                        }
                    }
                });
                sampler.start();
                ask(host, o, c, "USD", 0, o.control());
                run[0] = false;
                sampler.join();
                long peak = 0;
                for (MemoryPoolMXBean p : ManagementFactory.getMemoryPoolMXBeans()) {
                    if (p.getType() == MemoryType.HEAP) {
                        peak += p.getPeakUsage().getUsed();
                    }
                }
                long chunk = (long) 65_536 * SCENARIOS * 8;
                long chunks = 2 * chunk;                                // the builder's full chunk and the permuted copy's
                long cut = (long) n * SCENARIOS * 8;                    // the last chunk cut to its rows at build()
                System.gc();
                long held = used() - before;
                over[k] = live[0] - before;
                out.add(String.format("{\"rows\":%d,\"scenarios\":%d,\"liveMax\":%d,\"peak\":%d,\"before\":%d,\"peakOverBefore\":%d,\"wholeChunks\":%d,"
                        + "\"cutCopy\":%d,\"bytesPerRowPlan\":%.1f,\"heldAfter\":%d}", n, SCENARIOS, live[0], peak, before, peak - before, chunks, cut,
                        (live[0] - before - chunks - 2.0 * cut) / n, held));
                o.session().close();
            }
        }
        double slope = (over[2] - over[0]) / (ns[2] - ns[0]);
        String json = "{\"tag\":\"" + System.getProperty("v2.tag", "base") + "\",\"slopeBytesPerRow\":" + String.format("%.1f", slope)
                + ",\"slopeLessCutCopy\":" + String.format("%.1f", slope - 16.0 * SCENARIOS) + ",\"points\":[" + String.join(",", out) + "]}";
        Path dir = Path.of(System.getenv().getOrDefault("V2_OUT", System.getProperty("user.home") + "/drishti-bench-scratch/v2"));
        Files.createDirectories(dir);
        Files.writeString(dir.resolve("s0-" + System.getProperty("v2.tag", "base") + ".json"), json + "\n");
        System.out.println(json);
    }

    private static long used() {
        Runtime r = Runtime.getRuntime();
        return r.totalMemory() - r.freeMemory();
    }
}
