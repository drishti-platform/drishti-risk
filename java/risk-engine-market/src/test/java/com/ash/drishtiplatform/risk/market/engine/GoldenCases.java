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

import com.ash.drishtiplatform.api.engine.EngineException;
import com.ash.drishtiplatform.api.engine.ImageWriter;
import com.ash.drishtiplatform.api.engine.host.ImageFile;
import com.ash.drishtiplatform.risk.kernel.scope.HierarchySpec;
import com.ash.drishtiplatform.risk.kernel.vector.ParallelSums;
import com.ash.drishtiplatform.risk.market.calc.CurrencyBook;
import com.ash.drishtiplatform.risk.market.calc.ScenarioFx;
import com.ash.drishtiplatform.risk.market.calc.VarBook;
import com.ash.drishtiplatform.risk.market.calc.VarHotFile;
import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.time.Clock;
import java.time.DayOfWeek;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.SplittableRandom;
import java.util.concurrent.Executors;

/**
 * The golden cases of a kept book's image: each case a fixed stream of rows (one generator, {@code SplittableRandom(42)}, drawn in
 * arrival order so nothing holds the vectors) built into a book and written in the hot layout through {@link ImageFile}; the image's
 * SHA-256 is the golden. How the builder holds its rows is the caller's ({@link Maker}); everything else is here, written against the
 * API the heap build always had, so the sums recorded on the heap build hold for any other way of holding the rows.
 */
final class GoldenCases {

    static final LocalDate DATE = LocalDate.of(2026, 1, 2);
    static final Clock CLOCK = Clock.fixed(Instant.parse("2026-01-02T00:00:00Z"), ZoneOffset.UTC);
    private static final int[] MIXED = {1, 3, 2, 4};

    /** One case: its rows' shape and the options the book is built with. */
    record Spec(String id, int trades, int[] pattern, int scenarios, boolean sorted, boolean letters, boolean rates, boolean convert,
            boolean special, long pieceBytes) {}

    static final List<Spec> ALL = List.of(
            new Spec("G1", 300, MIXED, 64, false, false, false, false, false, 0),
            new Spec("G2", 300, MIXED, 64, true, false, false, false, false, 0),
            new Spec("G3", 300, MIXED, 64, false, true, false, false, false, 0),
            new Spec("G4", 300, MIXED, 64, false, false, true, false, false, 0),
            new Spec("G5", 300, MIXED, 64, false, false, true, true, false, 0),
            new Spec("G6", 300, MIXED, 64, false, false, false, false, true, 0),
            new Spec("G7", 300, new int[] {1}, 64, false, false, false, false, false, 0),
            new Spec("G8", 4000, MIXED, 512, false, false, false, false, false, 1L << 20));

    /** Makes the book's builder over this image writer: {@code rows} rows of {@code dates.size()} scenarios will arrive. */
    @FunctionalInterface
    interface Maker {
        VarBook.Builder make(ImageWriter w, LocalDate date, String set, List<LocalDate> dates, int rows);
    }

    /** The builder of the heap build: float64 chunks on the heap. */
    static final Maker HEAP = (w, date, set, dates, rows) -> new VarBook.Builder(date, set, dates, MarketOptions.ROWS_PER_CHUNK, Long.MAX_VALUE).clock(CLOCK);

    /** The builder of the streamed build: the rows in the host's scratch, as the engine builds a kept book. */
    static final Maker SCRATCH = (w, date, set, dates, rows) -> new VarBook.Builder(date, set, dates, MarketImage.rows(w).apply(dates.size())).clock(CLOCK);

    private GoldenCases() {
    }

    static List<LocalDate> dates(int n) {
        List<LocalDate> out = new ArrayList<>();
        for (LocalDate d = LocalDate.parse("2024-01-02"); out.size() < n; d = d.plusDays(1)) {
            if (d.getDayOfWeek() != DayOfWeek.SATURDAY && d.getDayOfWeek() != DayOfWeek.SUNDAY) {
                out.add(d);
            }
        }
        return out;
    }

    static ScenarioFx.Rates rates(String ccy, double base, int n) {
        double[] s = new double[n];
        for (int j = 0; j < n; j++) {
            s[j] = base * (1 + 0.001 * ((j % 11) - 5));
        }
        return new ScenarioFx.Rates(ccy, base, s, "supplied");
    }

    private static List<HierarchySpec> hierarchies(Spec s) {
        List<HierarchySpec> h = new ArrayList<>();
        h.add(new HierarchySpec("MGMT", "Management", List.of("LEGAL_ENTITY", "DESK", "TT_BOOK"), List.of("legal-entity", "desk", "book"), "BANK",
                "Bank", true, null, null, null));
        if (s.letters()) {
            h.add(new HierarchySpec("LL", "Limit letters", List.of("LIMIT_LETTER", "DESK"), null, null, null, false, "LL", null, null));
        }
        return h;
    }

    /** The builder's hierarchies and FX, as the engine's book sets them. */
    static void configure(VarBook.Builder b, Spec s) {
        b.columnHierarchies(hierarchies(s), Map.of());
        if (s.rates()) {
            Map<String, ScenarioFx.Rates> r = Map.of("EUR", rates("EUR", 1.08, s.scenarios()), "GBP", rates("GBP", 1.27, s.scenarios()));
            b.currencyRates(r::get);
        }
    }

    /** Streams the case's trades into {@code b}: one vector at a time, the generator keeping none. */
    static void feed(VarBook.Builder b, Spec s) {
        int[] posOf = new int[s.trades()];
        int k = 0;
        for (int slot = 0; slot < s.trades(); k++) {
            for (int m = 0; m < s.pattern()[k % s.pattern().length] && slot < s.trades(); m++) {
                posOf[slot++] = k;
            }
        }
        List<String> cols = b.textColumns();
        int w = s.scenarios();
        SplittableRandom rng = new SplittableRandom(42);
        double[] v = new double[w];
        String[] ccys = {"USD", "EUR", "GBP"};
        for (int idx = 0; idx < s.trades(); idx++) {
            int slot = s.sorted() ? idx : (int) ((idx * 7919L) % s.trades());
            int pos = posOf[slot];
            for (int j = 0; j < w; j++) {
                v[j] = gaussian(rng) * 1e5;
            }
            if (s.special()) {
                if (idx % 7 == 0) {
                    v[0] = -0.0;
                }
                if (idx == 5) {
                    v[1] = Double.NaN;
                }
                if (idx % 13 == 0) {
                    v[2] = idx % 2 == 0 ? 1e300 : -1e300;
                }
                if (idx % 17 == 0) {
                    v[3] = Double.MIN_VALUE * (idx + 1);
                }
                if (idx % 19 == 0) {
                    v[4] = -3 * Double.MIN_VALUE;
                }
            }
            String[] t = new String[cols.size()];
            put(cols, t, "POSITION_ID", String.format("P%04d", pos));
            put(cols, t, "LEGAL_ENTITY", "LE" + pos / 60);
            put(cols, t, "DESK", String.format("D%02d", pos / 15));
            put(cols, t, "TT_BOOK", String.format("B%03d", pos / 5));
            put(cols, t, "CURRENCY", "USD");
            put(cols, t, "PRODUCT_TYPE", "SWAP");
            put(cols, t, "INSTRUMENT_ID", "I" + pos);
            put(cols, t, "POSITION_RULE", "BY_TRADE");
            if (s.letters()) {
                put(cols, t, "LIMIT_LETTER", "L" + pos % 7);
            }
            if (s.rates()) {
                put(cols, t, "PV_CURRENCY", ccys[pos % 3]);
            }
            b.trade(String.format("T%06d", idx), v, w, t, new double[] {1 + idx % 5, gaussian(rng) * 1e4});
        }
    }

    private static double gaussian(SplittableRandom r) {
        double u = 0;
        for (int i = 0; i < 12; i++) {
            u += r.nextDouble();
        }
        return u - 6;                                                   // the sum of twelve: close enough to normal, and exactly reproducible
    }

    private static void put(List<String> cols, String[] t, String col, String value) {
        int i = cols.indexOf(col);
        if (i >= 0) {
            t[i] = value;
        }
    }

    /** Builds the case through {@code maker} and writes its image to {@code dir/<id>.kept}; the file. */
    static Path image(Spec s, Path dir, Maker maker) throws IOException, EngineException {
        Path file = dir.resolve(s.id() + ".kept");
        Map<String, Object> header = new LinkedHashMap<>();
        header.put("engine", "golden");
        header.put("name", s.id());
        try (ParallelSums sums = new ParallelSums(Executors.newFixedThreadPool(4), 4, 4096, null)) {
            ImageFile.write(file, header, w -> {
                List<LocalDate> dates = dates(s.scenarios());
                VarBook book;
                if (s.convert()) {
                    VarBook.Builder usd = HEAP.make(w, DATE, "HS", dates, s.trades());
                    configure(usd, s);
                    feed(usd, s);
                    VarBook u = usd.build(sums).withFloat32Rows();
                    VarBook.Builder target = maker.make(w, DATE, "HS", dates, s.trades());
                    target.clock(CLOCK);
                    book = CurrencyBook.convert(u, rates("EUR", 1.08, s.scenarios()), target, sums).book();
                } else {
                    VarBook.Builder b = maker.make(w, DATE, "HS", dates, s.trades());
                    configure(b, s);
                    feed(b, s);
                    book = b.build(sums);
                }
                try {
                    VarHotFile.write(MarketImage.sink(w), book, com.ash.drishtiplatform.risk.kernel.vector.MappedMatrix.Type.FLOAT32, null, CLOCK);
                } catch (IOException e) {
                    throw new UncheckedIOException(e);
                }
                book.close();
            }, true, com.ash.drishtiplatform.api.engine.host.KeptImages.Mapper.JDK, com.ash.drishtiplatform.api.engine.host.KeptImages.Room.FREE_SPACE,
                    new java.util.concurrent.atomic.AtomicLong(), s.pieceBytes() > 0 ? s.pieceBytes() : ImageFile.PIECE_BYTES);
        }
        return file;
    }

    static String sha256(Path file) throws Exception {
        MessageDigest d = MessageDigest.getInstance("SHA-256");
        try (InputStream in = Files.newInputStream(file)) {
            byte[] buf = new byte[1 << 20];
            for (int n; (n = in.read(buf)) > 0; ) {
                d.update(buf, 0, n);
            }
        }
        return HexFormat.of().formatHex(d.digest());
    }

    /** The golden line of a case: {@code sha256 size name}. */
    static String line(Spec s, Path file) throws Exception {
        return sha256(file) + " " + Files.size(file) + " " + s.id();
    }
}
