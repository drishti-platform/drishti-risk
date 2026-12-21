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

import com.ash.drishtiplatform.api.engine.Lease;
import com.ash.drishtiplatform.api.engine.host.ImageFile;
import com.ash.drishtiplatform.api.engine.host.KeptImages;
import com.ash.drishtiplatform.risk.kernel.scope.HierarchySpec;
import com.ash.drishtiplatform.risk.kernel.vector.ParallelSums;
import com.ash.drishtiplatform.risk.market.calc.ScenarioFx;
import com.ash.drishtiplatform.risk.market.calc.VarBook;
import com.ash.drishtiplatform.risk.market.calc.VarHotFile;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.lang.management.ManagementFactory;
import java.lang.management.MemoryPoolMXBean;
import java.lang.management.MemoryType;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.SplittableRandom;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicLong;
import java.util.stream.Stream;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * The heap a kept book's build holds does not grow with its rows times their values. Run in its own JVM of {@code -Xmx128m}
 * (the {@code heap-ceiling} surefire execution): 10,000 trades in 2,000 positions of 4 books, 2 currencies, 17,000 scenarios arriving in a
 * shuffled order are 1.36 GB of rows, ten times the heap. The build seals, its scratch is that large, the heap live after a collection stays under 96 MB,
 * no part file is left, the image reopens with finite aggregates, and a second identical build gives the same SHA-256.
 */
@Tag("heap-ceiling")
class KeptBuildHeapCeilingTest {

    static final int TRADES = 10_000;
    static final int POSITIONS = 2_000;
    static final int SCENARIOS = 17_000;

    @Test
    void aBookTenTimesTheHeapIsBuiltAndSealed() throws Exception {
        String base = System.getenv("TMPDIR");
        Path dir = base == null ? Files.createTempDirectory("kept-ceiling-") : Files.createTempDirectory(Path.of(base), "kept-ceiling-");
        try {
            for (MemoryPoolMXBean p : ManagementFactory.getMemoryPoolMXBeans()) {
                p.resetPeakUsage();
            }
            long[] scratch = {0};
            long[] live = {0};                                          // the most the collector found live after a collection (all heap pools together)
            Thread sampler = new Thread(() -> {
                while (!Thread.currentThread().isInterrupted()) {
                    long sum = 0;
                    for (MemoryPoolMXBean p : ManagementFactory.getMemoryPoolMXBeans()) {
                        if (p.getType() == MemoryType.HEAP && p.getCollectionUsage() != null) {
                            sum += p.getCollectionUsage().getUsed();
                        }
                    }
                    live[0] = Math.max(live[0], sum);
                    try {
                        Thread.sleep(20);
                    } catch (InterruptedException e) {
                        return;
                    }
                }
            }, "heap-live-sampler");
            sampler.setDaemon(true);
            sampler.start();
            String first;
            try {
                first = build(dir.resolve("a"), scratch);
            } finally {
                sampler.interrupt();
                sampler.join();
            }
            long maxMemory = Runtime.getRuntime().maxMemory();
            assertThat(scratch[0]).as("the scratch rows, against the heap").isGreaterThanOrEqualTo(10 * maxMemory);
            System.out.printf("kept build of %,d trades x %,d scenarios: scratch %,d bytes, heap max %,d, live after collections %,d%n", TRADES, SCENARIOS,
                    scratch[0], maxMemory, live[0]);
            assertThat(live[0]).as("the heap the build holds live after a collection").isLessThanOrEqualTo(96L << 20);
            assertThat(parts(dir)).as("no part or scratch file is left").isZero();
            String second = build(dir.resolve("b"), new long[1]);
            assertThat(second).as("a second identical build").isEqualTo(first);
        } finally {
            try (Stream<Path> s = Files.walk(dir)) {
                s.sorted(java.util.Comparator.reverseOrder()).forEach(p -> p.toFile().delete());
            }
        }
    }

    private static long parts(Path dir) throws IOException {
        try (Stream<Path> s = Files.walk(dir)) {
            return s.filter(p -> p.getFileName().toString().endsWith(".part")).count();
        }
    }

    /** One build through the host's writer; the image's SHA-256. {@code scratchBytes[0]}: the scratch's size at its largest. */
    private static String build(Path dir, long[] scratchBytes) throws Exception {
        Path file = dir.resolve("book.kept");
        AtomicLong live = new AtomicLong();
        long[] most = {0};
        Map<String, Object> header = new LinkedHashMap<>();
        header.put("engine", "ceiling");
        header.put("name", "book");
        try (ParallelSums sums = new ParallelSums(Executors.newFixedThreadPool(4), 4, 4096, null)) {
            ImageFile.write(file, header, w -> {
                List<LocalDate> dates = GoldenCases.dates(SCENARIOS);
                VarBook.Builder b = new VarBook.Builder(GoldenCases.DATE, "HS", dates, MarketImage.rows(w).apply(SCENARIOS)).clock(GoldenCases.CLOCK);
                b.columnHierarchies(List.of(new HierarchySpec("MGMT", "Management", List.of("LEGAL_ENTITY", "DESK", "TT_BOOK"), List.of("legal-entity", "desk", "book"),
                        "BANK", "Bank", true, null, null, null)), Map.of());
                b.currencyRates(c -> "EUR".equals(c) ? GoldenCases.rates("EUR", 1.08, SCENARIOS) : null);
                List<String> cols = b.textColumns();
                SplittableRandom rng = new SplittableRandom(5);
                double[] v = new double[SCENARIOS];
                for (int idx = 0; idx < TRADES; idx++) {
                    int pos = (int) ((idx * 7919L) % TRADES) / 5;           // shuffled arrival, 5 trades a position
                    for (int j = 0; j < SCENARIOS; j++) {
                        v[j] = rng.nextDouble() * 1e5 - 5e4;
                    }
                    String[] t = new String[cols.size()];
                    t[cols.indexOf("POSITION_ID")] = String.format("P%04d", pos);
                    t[cols.indexOf("LEGAL_ENTITY")] = "LE0";
                    t[cols.indexOf("DESK")] = "D" + pos / 1000;
                    t[cols.indexOf("TT_BOOK")] = "B" + pos / 500;
                    t[cols.indexOf("CURRENCY")] = "USD";
                    t[cols.indexOf("PV_CURRENCY")] = pos % 2 == 0 ? "USD" : "EUR";
                    b.trade(String.format("T%06d", idx), v, SCENARIOS, t, new double[] {1, rng.nextDouble() * 1e4});
                    most[0] = Math.max(most[0], live.get());
                }
                VarBook book = b.build(sums);
                try {
                    VarHotFile.write(MarketImage.sink(w), book, com.ash.drishtiplatform.risk.kernel.vector.MappedMatrix.Type.FLOAT32, null, GoldenCases.CLOCK);
                } catch (IOException e) {
                    throw new UncheckedIOException(e);
                }
                book.close();
            }, true, KeptImages.Mapper.JDK, KeptImages.Room.FREE_SPACE, live, ImageFile.PIECE_BYTES);
        }
        scratchBytes[0] = most[0];
        ImageFile.Mapped m = ImageFile.open(file, KeptImages.Mapper.JDK, h -> true);
        try {
            var aggs = m.doubles("AGGS", null, Lease.FOREVER);
            assertThat(aggs.rows()).isPositive();
            for (int r = 0; r < aggs.rows(); r++) {
                for (int j = 0; j < SCENARIOS; j += 97) {
                    assertThat(Double.isFinite(aggs.value(r, j))).as("AGGS row %d scenario %d", r, j).isTrue();
                }
            }
            var pmat = m.floats("PMAT", null, Lease.FOREVER);
            assertThat(pmat.rows()).isEqualTo(POSITIONS);
            for (int r = 0; r < pmat.rows(); r += 13) {
                assertThat(Float.isFinite(pmat.value(r, 5))).isTrue();
            }
        } finally {
            m.release();
        }
        return GoldenCases.sha256(file);
    }
}
