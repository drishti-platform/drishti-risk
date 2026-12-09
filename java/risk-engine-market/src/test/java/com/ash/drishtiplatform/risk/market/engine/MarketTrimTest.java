/*
 * Project Drishti · Any data. Any domain. One grammar.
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

import com.ash.drishtiplatform.api.engine.Answer;
import com.ash.drishtiplatform.api.engine.host.Budget;
import com.ash.drishtiplatform.api.engine.host.HostControl;
import com.ash.drishtiplatform.api.engine.tck.Cases;
import com.ash.drishtiplatform.api.engine.tck.KitHost;
import com.ash.drishtiplatform.api.engine.tck.RachanaEl;
import com.ash.drishtiplatform.risk.market.calc.VarBook;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Design S2 (T-S2-5) and the heap review's items 2 and 3: the position vectors a book keeps are kept only in room the engine's budget
 * grants, in steps, and are inside {@code memoryBytes()}; {@code trim} gives back warm state in order (derived measures, position caches,
 * extras, then books not asked within the grace), never the book the session was opened for, and the next ask of a trimmed book maps
 * its kept image (no build transient).
 */
class MarketTrimTest {

    static final long MB = 1L << 20;
    static final int POSITIONS = 10_000;
    static final int ASKED = 20;

    @TempDir
    Path work;

    /** Each position's VaR in a row set of {@code n} rows ({@code scope-contributions}, part-by position): every position's vector read. */
    static Answer askParts(KitHost host, KitHost.Opened o, Cases.Case c, int from, int n, HostControl control) throws Exception {
        List<Integer> rows = java.util.stream.IntStream.range(from, from + n).boxed().toList();
        Map<String, Object> params = Map.of("scenario-set", "", "window", 0, "currency", "USD", "rows", rows, "part-by", "position", "top", 10);
        Cases.Case asked = new Cases.Case(c.suite(), c.engine(), null, c.id(), c.source(), false, c.given(),
                new Cases.Ask(List.of("scope-contributions"), params, "all", 0), c.expect(), null, List.of(), c.laws(), null);
        var r = KitHost.request(host.descriptor(), asked, MarketBookReservationTest.variation(0));
        return host.within(() -> o.session().ask(r, control));
    }

    /** Asks the contributions of {@link #ASKED} row sets of 1,000 positions each (every position of the book read twice); answers ms. */
    static long positions(KitHost host, KitHost.Opened o, Cases.Case c) throws Exception {
        long t0 = System.nanoTime();
        for (int i = 0; i < ASKED; i++) {
            Answer a = askParts(host, o, c, (i % 10) * 1_000, 1_000, o.control());
            assertThat(a.table("scope-contributions").rows()).isPositive();
        }
        return (System.nanoTime() - t0) / 1_000_000;
    }

    @Test
    void positionVectorsAreKeptOnlyInRoomTheBudgetGrantsAndCountedInTheSessionsWeight() throws Exception {
        KitHost host = new KitHost(KitHost.of(MarketRiskEngine.class), work, new RachanaEl());
        Cases.Case c = MarketBookReservationTest.given(host, "heap", POSITIONS, null);
        try (KitHost.Opened o = host.open(c, MarketBookReservationTest.variation(768 * MB))) {
            Budget budget = o.context().budget();
            MarketBookReservationTest.ask(host, o, c, "USD", 0, o.control());
            MarketSession s = (MarketSession) o.session();
            VarBook book = s.built().iterator().next().book();
            long bookOnly = budget.used();

            book.positionCacheGrant(null);                              // before: no cache (Risk 236e9a3), summed on every ask
            positions(host, o, c);
            long before = positions(host, o, c);
            assertThat(book.positionCached()).isZero();

            book.positionCacheGrant(sGrant(s));                         // after: the budget grants the cache its room
            positions(host, o, c);                                      // the first pass sums and keeps
            long after = positions(host, o, c);
            System.out.printf("%d contributions asks of 1,000 positions each, part-by position, at %,d positions x 509 scenarios (heap tier): %d ms "
                    + "summed on each ask, %d ms with the granted position cache (%,d bytes kept, %,d reserved)%n", ASKED, POSITIONS, before, after,
                    book.positionCached(), budget.used() - bookOnly);
            assertThat(book.positionCached()).as("vectors kept").isPositive();
            assertThat(budget.used() - bookOnly).as("at most the session's cap").isLessThanOrEqualTo(MarketSession.POSITION_CACHE_MAX);
            assertThat(budget.used() - bookOnly).as("the cache's room is reserved from the engine's budget")
                    .isGreaterThanOrEqualTo(book.positionCached());
            assertThat(s.memoryBytes()).as("and inside the session's weight").isGreaterThanOrEqualTo(bookOnly + book.positionCached());

            long gave = s.trim(Long.MAX_VALUE);
            assertThat(gave).isPositive();
            assertThat(book.positionCached()).as("a trim drops the cache").isZero();
            assertThat(budget.used()).as("and gives its room back").isLessThanOrEqualTo(bookOnly);
        }
    }

    @Test
    void wholePositionMeasuresAreBoundedPerBookAndMadeAgainWithTheSameBitsPastTheBound() throws Exception {
        KitHost host = new KitHost(KitHost.of(MarketRiskEngine.class), work, new RachanaEl());
        Cases.Case c = MarketBookReservationTest.given(host, "heap", POSITIONS, null);
        try (KitHost.Opened o = host.open(c, MarketBookReservationTest.variation(768 * MB))) {
            MarketBookReservationTest.ask(host, o, c, "USD", 0, o.control());
            MarketSession s = (MarketSession) o.session();
            MarketBooks.Built built = s.built().iterator().next();
            MarketDerived d = built.derived();
            d.dropMeasures();
            long base = d.bytes();
            java.util.List<com.ash.drishtiplatform.risk.market.calc.VarCalc.Measures> first = new java.util.ArrayList<>();
            for (int pi = 0; pi < POSITIONS; pi++) {
                first.add(d.position(pi));
            }
            long kept = d.bytes() - base;
            assertThat(kept).as("kept measures stay inside the bound").isPositive().isLessThanOrEqualTo(MarketDerived.POSITION_MEASURES_MAX);
            int last = POSITIONS - 1;
            var again = d.position(last);
            assertThat(again).as("past the bound: made again, not kept").isNotSameAs(first.get(last));
            assertThat(again.var()).isEqualTo(first.get(last).var());
            assertThat(again.es()).isEqualTo(first.get(last).es());
            assertThat(again.order()).containsExactly(first.get(last).order());
            assertThat(again.tail()).containsExactly(first.get(last).tail());
            assertThat(d.position(0)).as("inside the bound: kept").isSameAs(first.get(0));
            assertThat(d.bytes() - base).as("asking again keeps nothing more").isEqualTo(kept);
            d.dropMeasures();
            assertThat(d.bytes()).as("a trim gives the room back").isEqualTo(base);
            assertThat(d.position(last).var()).as("and the bound counts from zero again").isEqualTo(first.get(last).var());
            assertThat(d.position(last)).isSameAs(d.position(last));
        }
    }

    /** The session's granter as a book sees it (the one the session wires at build). */
    static java.util.function.LongPredicate sGrant(MarketSession s) throws Exception {
        java.lang.reflect.Method m = MarketSession.class.getDeclaredMethod("grantCache", long.class);
        m.setAccessible(true);
        return bytes -> {
            try {
                return (Boolean) m.invoke(s, bytes);
            } catch (ReflectiveOperationException e) {
                throw new IllegalStateException(e);
            }
        };
    }

    @Test
    void trimClosesBooksOutsideTheGraceButNeverTheOpenedOneAndTheNextAskMapsTheImage() throws Exception {
        KitHost host = new KitHost(KitHost.of(MarketRiskEngine.class), work, new RachanaEl());
        Cases.Case c = MarketBookReservationTest.given(host, "mapped", 2_000, null);
        try (KitHost.Opened o = host.open(c, MarketBookReservationTest.variation(768 * MB))) {
            Budget budget = o.context().budget();
            for (String currency : List.of("USD", "EUR", "GBP")) {
                MarketBookReservationTest.ask(host, o, c, currency, 0, o.control());
            }
            MarketSession s = (MarketSession) o.session();
            assertThat(s.built()).hasSize(3);
            long held = s.memoryBytes();

            assertThat(s.trim(Long.MAX_VALUE)).as("within the grace: measures and caches only").isLessThan(held);
            assertThat(s.built()).as("books asked within the grace stay").hasSize(3);

            s.bookGrace(Duration.ZERO);
            long weight = s.memoryBytes();
            long gave = s.trim(Long.MAX_VALUE);
            assertThat(s.built()).as("the opened book stays, the other currencies' go").hasSize(1);
            assertThat(s.built().iterator().next().book()).isNotNull();
            assertThat(s.memoryBytes()).as("memoryBytes falls by what trim answered").isEqualTo(weight - gave);
            assertThat(budget.used()).as("the ledger follows").isLessThanOrEqualTo(s.memoryBytes());

            long peak = budget.peak();
            MarketBookReservationTest.ask(host, o, c, "EUR", 0, o.control());
            assertThat(s.built()).hasSize(2);
            assertThat(budget.peak()).as("a trimmed book comes back from its kept image: no build transient").isEqualTo(peak);
        }
    }
}
