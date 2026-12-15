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
import java.util.Arrays;
import java.util.List;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * The first ask of a kept book (the build) over 10,000 rows by 509 scenarios: its wall time and the heap pools' peak over what the test held
 * before it, 3 warm-ups and 7 runs, medians. The same file runs on the base and on the lane; {@code -Dv2.tag=base|lane} names the output
 * {@code $V2_OUT/bench-<tag>.json} (default {@code ~/drishti-bench-scratch/v2}).
 */
@Tag("load")
class KeptBuildBench {

    static final int ROWS = 10_000;
    static final long MB = 1L << 20;
    @TempDir
    Path work;

    @Test
    void firstAskOfAKeptBook() throws Exception {
        List<Long> ms = new ArrayList<>();
        List<Long> heap = new ArrayList<>();
        for (int run = 0; run < 10; run++) {
            KitHost host = new KitHost(KitHost.of(MarketRiskEngine.class), work.resolve("r" + run), new RachanaEl());
            Cases.Case c = given(host, "mapped", ROWS, null);
            try (KitHost.Opened o = host.open(c, variation(768 * MB))) {
                System.gc();
                for (MemoryPoolMXBean p : ManagementFactory.getMemoryPoolMXBeans()) {
                    p.resetPeakUsage();
                }
                long before = used();
                long t0 = System.nanoTime();
                ask(host, o, c, "USD", 0, o.control());
                long took = (System.nanoTime() - t0) / 1_000_000;
                long peak = 0;
                for (MemoryPoolMXBean p : ManagementFactory.getMemoryPoolMXBeans()) {
                    if (p.getType() == MemoryType.HEAP) {
                        peak += p.getPeakUsage().getUsed();
                    }
                }
                o.session().close();
                if (run >= 3) {
                    ms.add(took);
                    heap.add(peak - before);
                }
            }
        }
        String tag = System.getProperty("v2.tag", "base");
        String json = String.format("{\"tag\":\"%s\",\"rows\":%d,\"scenarios\":%d,\"buildMs\":%s,\"medianMs\":%d,\"heapPeakOverBefore\":%s,\"medianHeap\":%d}",
                tag, ROWS, SCENARIOS, ms, median(ms), heap, median(heap));
        Path dir = Path.of(System.getenv().getOrDefault("V2_OUT", System.getProperty("user.home") + "/drishti-bench-scratch/v2"));
        Files.createDirectories(dir);
        Files.writeString(dir.resolve("bench-" + tag + ".json"), json + "\n");
        System.out.println(json);
    }

    private static long median(List<Long> v) {
        long[] a = v.stream().mapToLong(Long::longValue).toArray();
        Arrays.sort(a);
        return a[a.length / 2];
    }

    private static long used() {
        Runtime r = Runtime.getRuntime();
        return r.totalMemory() - r.freeMemory();
    }
}
