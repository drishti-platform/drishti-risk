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
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.ash.drishtiplatform.api.engine.Answer;
import com.ash.drishtiplatform.api.engine.EngineException;
import com.ash.drishtiplatform.api.engine.host.Budget;
import com.ash.drishtiplatform.api.engine.host.HostControl;
import com.ash.drishtiplatform.api.engine.tck.Cases;
import com.ash.drishtiplatform.api.engine.tck.KitHost;
import com.ash.drishtiplatform.api.engine.tck.RachanaEl;
import java.nio.file.Path;
import java.time.DayOfWeek;
import java.time.LocalDate;
import java.util.AbstractList;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * The host's memory ledger holds what a market-risk book really holds (i9b S1, I9B_MEMORY_SPEED_REVIEW item 1): a build reserves its
 * transient (16 MB + 16 bytes a scenario and row) only while the book is built on the heap; once built the reservation is the book's held
 * bytes (a mapped book: its skeleton, the rows are the host's mapped pages); a failed build gives its reservation back. 10,000 positions
 * by 509 scenarios, the build's own estimate 93.7 MB a book (the local cap of 10,000 positions); the vectors are computed, not stored.
 */
class MarketBookReservationTest {

    static final int POSITIONS = 10_000;
    static final int SCENARIOS = 509;
    static final long MB = 1L << 20;
    static final long ESTIMATE = 16 * MB + 16L * SCENARIOS * POSITIONS;
    /** A kept book's build: its rows are the host's scratch, so it reserves what it holds per row beside them. */
    static final long KEPT_ESTIMATE = 16 * MB + MarketSession.KEPT_ROW_BYTES * POSITIONS;
    static final List<String> CURRENCIES = List.of("USD", "EUR", "GBP", "JPY", "CAD");

    @TempDir
    Path work;

    @Test
    void aBuiltBookHoldsItsRealSizeNotTheBuildEstimate() throws Exception {
        KitHost host = new KitHost(KitHost.of(MarketRiskEngine.class), work, new RachanaEl());
        Cases.Case c = given(host, "mapped", POSITIONS, null);
        long held;
        try (KitHost.Opened o = host.open(c, variation(768 * MB))) {
            Budget budget = o.context().budget();
            assertThat(budget.used()).as("nothing is reserved before a book is asked").isZero();
            Answer a = ask(host, o, c, "USD", 0, o.control());
            assertThat(a.table("headline").rows()).isPositive();
            MarketSession s = (MarketSession) o.session();
            assertThat(s.built()).hasSize(1);
            MarketBooks.Built b = s.built().iterator().next();
            long now = s.held(b);
            long skeleton = now - b.derived().bytes();
            held = budget.used();
            System.out.printf("market-risk book at %,d positions x %,d scenarios: build estimate %,d bytes (peak reserved %,d); held after"
                    + " the build %,d bytes (skeleton %,d; mapped rows %,d not counted); session memoryBytes %,d%n", POSITIONS, SCENARIOS,
                    ESTIMATE, budget.peak(), held, skeleton, b.book().vectorBytes(), s.memoryBytes());
            assertThat(budget.peak()).as("the build reserved its transient while it built (a kept book's rows are the host's scratch)")
                    .isGreaterThanOrEqualTo(KEPT_ESTIMATE).isLessThan(ESTIMATE);
            assertThat(skeleton).as("the mapped rows are the host's pages, not the session's heap").isEqualTo(b.book().heapBytes() - b.book().vectorBytes());
            assertThat(held).as("the ledger holds the book's held bytes").isBetween(skeleton, now);
            assertThat(held).as("the ledger holds the skeleton, not the build estimate").isLessThan(ESTIMATE / 4);
            o.session().close();
            assertThat(budget.used()).as("a closed session holds nothing").isZero();
        }
        // a second session of the same inputs finds the kept image: it maps it and reserves only what it holds
        try (KitHost.Opened o = host.open(c, variation(768 * MB))) {
            ask(host, o, c, "USD", 0, o.control());
            Budget budget = o.context().budget();
            System.out.printf("a found image: peak reserved %,d bytes, held %,d bytes%n", budget.peak(), budget.used());
            assertThat(budget.peak()).as("a found image reserves no build transient").isLessThan(ESTIMATE / 4);
            assertThat(budget.used()).isEqualTo(held);
        }
    }

    @Test
    void tenCurrencyAndWindowBooksFitTheEnginesBudget() throws Exception {
        KitHost host = new KitHost(KitHost.of(MarketRiskEngine.class), work, new RachanaEl());
        Cases.Case c = given(host, "mapped", POSITIONS, null);
        try (KitHost.Opened o = host.open(c, variation(768 * MB))) {
            Budget budget = o.context().budget();
            for (int window : new int[] {0, 250}) {
                for (String currency : CURRENCIES) {
                    assertThat(ask(host, o, c, currency, window, o.control()).table("headline").rows()).isPositive();
                }
            }
            MarketSession s = (MarketSession) o.session();
            assertThat(s.built()).hasSize(10);
            System.out.printf("ten books (5 currencies x 2 windows) at %,d positions: held %,d bytes of %,d, peak %,d, refusals %d; the build"
                    + " estimates together %,d bytes%n", POSITIONS, budget.used(), budget.limit(), budget.peak(), budget.refusals(), 10 * ESTIMATE);
            assertThat(budget.refusals()).isZero();
            assertThat(budget.used()).as("ten books hold their skeletons, well inside one book's build estimate").isLessThan(ESTIMATE);
            assertThat(budget.used()).as("the ledger is what the session holds").isLessThanOrEqualTo(s.memoryBytes());
            assertThat(budget.peak()).as("one build's transient at a time").isLessThan(2 * ESTIMATE);
        }
    }

    @Test
    void aFailedBuildGivesItsReservationBack() throws Exception {
        for (String tier : List.of("heap", "mapped")) {
            KitHost host = new KitHost(KitHost.of(MarketRiskEngine.class), work.resolve(tier), new RachanaEl());
            HostControl[] cancel = {null};
            Cases.Case c = given(host, tier, 2_000, cancel);
            try (KitHost.Opened o = host.open(c, variation(768 * MB))) {
                Budget budget = o.context().budget();
                cancel[0] = o.control();                                // the vectors' first read cancels the ask mid-build
                HostControl asking = cancel[0];
                assertThatThrownBy(() -> ask(host, o, c, "USD", 0, asking)).as(tier).isInstanceOf(EngineException.class);
                assertThat(budget.peak()).as(tier + ": the build reserved").isPositive();
                assertThat(budget.used()).as(tier + ": a failed build holds nothing").isZero();
                cancel[0] = null;
                assertThat(ask(host, o, c, "USD", 0, o.control()).table("headline").rows()).as(tier + ": the engine is still usable").isPositive();
                assertThat(budget.used()).as(tier).isPositive();
            }
        }
    }

    static KitHost.Variation variation(long budget) {
        return KitHost.Variation.PLAIN.images(true).budget(budget);
    }

    static Answer ask(KitHost host, KitHost.Opened o, Cases.Case c, String currency, int window, com.ash.drishtiplatform.api.engine.Control control) throws Exception {
        Map<String, Object> params = Map.of("scenario-set", "", "window", window, "currency", currency);
        Cases.Case asked = new Cases.Case(c.suite(), c.engine(), null, c.id(), c.source(), false, c.given(),
                new Cases.Ask(List.of("headline"), params, "all", 0), c.expect(), null, List.of(), c.laws(), null);
        var r = KitHost.request(host.descriptor(), asked, variation(0));
        return host.within(() -> o.session().ask(r, control));
    }

    /** One scenario set of 509 business dates, {@code n} positions over 5 desks, FX for four currencies; every other input absent. */
    static Cases.Case given(KitHost host, String tier, int n, HostControl[] cancel) {
        return given(host, tier, n, SCENARIOS, cancel);
    }

    /** The same with {@code scenarios} scenarios (the P&amp;L of a position computed on read, as ever). */
    static Cases.Case given(KitHost host, String tier, int n, int scenarios, HostControl[] cancel) {
        List<String> dates = new ArrayList<>();
        LocalDate first = LocalDate.parse(scenarios <= SCENARIOS ? "2024-01-02" : "2000-01-03");   // every scenario day is before the business date
        for (LocalDate d = first; dates.size() < scenarios; d = d.plusDays(1)) {
            if (d.getDayOfWeek() != DayOfWeek.SATURDAY && d.getDayOfWeek() != DayOfWeek.SUNDAY) {
                dates.add(d.toString());
            }
        }
        List<Map<String, Object>> vectors = new ArrayList<>(n);
        for (int i = 0; i < n; i++) {
            Map<String, Object> m = new HashMap<>();
            m.put("VECTOR_ID", "V" + i);
            m.put("SCENARIO_SET_ID", "HS-509");
            m.put("POSITION_ID", String.format("P%06d", i));
            m.put("TRADE_STATUS", "NEW");
            m.put("CURRENCY", "USD");
            m.put("DESK", "D" + (i % 5));
            m.put("TT_BOOK", "B" + (i % 37));
            m.put("PNL", new Pnl(i, scenarios, cancel));
            vectors.add(m);
        }
        List<Map<String, Object>> fx = new ArrayList<>();
        double[] rates = {1.08, 1.27, 0.0067, 0.73};
        for (int k = 1; k < CURRENCIES.size(); k++) {
            double rate = rates[k - 1];
            fx.add(Map.of("FX_SCENARIO_ID", "FX-" + CURRENCIES.get(k), "SCENARIO_SET_ID", "HS-509", "CURRENCY", CURRENCIES.get(k), "RATE", rate,
                    "RATES", new AbstractList<Double>() {
                        @Override public Double get(int s) { return rate * (1 + 0.001 * ((s % 11) - 5)); }
                        @Override public int size() { return scenarios; }
                    }));
        }
        Map<String, List<Map<String, Object>>> rows = new TreeMap<>();
        host.descriptor().inputs().keySet().forEach(i -> rows.put(i, null));
        rows.put("pnl-vector", vectors);
        rows.put("scenario-set", List.of(Map.of("SCENARIO_SET_ID", "HS-509", "SET_TYPE", "HISTORICAL", "SCENARIO_DATES", String.join(",", dates))));
        rows.put("fx-scenario", fx);
        Map<String, Object> options = new LinkedHashMap<>();
        options.put("vector-tier", tier);
        options.put("hierarchies", List.of(Map.of("id", "MGMT", "title", "Management", "levels", "DESK", "level-names", "desk", "ids", "leaf",
                "root-id", "BANK", "root-name", "Bank")));
        return new Cases.Case("market-risk/book-reservation", "market-risk", null, "book-reservation-" + tier + "-" + n + (scenarios == SCENARIOS ? "" : "-" + scenarios), "a unit test", false,
                new Cases.Given(Map.of("date", "2026-01-13"), options, rows, Map.of(), Map.of()),
                new Cases.Ask(List.of("headline"), Map.of(), "all", 0), Map.of("status", "complete"), null, List.of(),
                new Cases.Laws(null, Set.of(), null), null);
    }

    /** A position's scenario P&amp;L, computed on read (nothing stored); its first read cancels {@code cancel[0]} when set. */
    static final class Pnl extends AbstractList<Double> implements java.util.RandomAccess {
        private final int row;
        private final int size;
        private final HostControl[] cancel;

        Pnl(int row, int size, HostControl[] cancel) {
            this.row = row;
            this.size = size;
            this.cancel = cancel;
        }

        @Override
        public Double get(int s) {
            if (cancel != null && cancel[0] != null) {
                cancel[0].cancel();
            }
            return (double) (((row * 7_919L + s * 104_729L) % 2_001) - 1_000) * 1.5;
        }

        @Override
        public int size() {
            return size;
        }
    }
}
