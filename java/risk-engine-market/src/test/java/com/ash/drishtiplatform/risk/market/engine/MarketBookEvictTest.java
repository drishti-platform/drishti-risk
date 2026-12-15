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

import com.ash.drishtiplatform.api.engine.EngineException;
import com.ash.drishtiplatform.api.engine.tck.Cases;
import com.ash.drishtiplatform.api.engine.tck.KitHost;
import com.ash.drishtiplatform.api.engine.tck.RachanaEl;
import java.lang.reflect.Method;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * A second currency book whose build transient does not fit beside an idle first book (still inside the grace) is built after one
 * eviction pass, not refused (DRS-1022); a book an ask in flight reads is never evicted; a refusal that eviction cannot cure stands.
 */
class MarketBookEvictTest {

    static final int POSITIONS = 2_000;
    /** A kept book's build transient (its rows are the host's scratch): what the session reserves while it builds. */
    static final long NEED = 16L * MarketBookReservationTest.MB + MarketSession.KEPT_ROW_BYTES * POSITIONS;

    @TempDir
    Path work;

    /** The bytes the USD book holds once built (measured on a roomy budget). */
    private long usdHeld() throws Exception {
        KitHost host = new KitHost(KitHost.of(MarketRiskEngine.class), work.resolve("probe"), new RachanaEl());
        Cases.Case c = MarketBookReservationTest.given(host, "mapped", POSITIONS, null);
        try (KitHost.Opened o = host.open(c, MarketBookReservationTest.variation(768L << 20))) {
            MarketBookReservationTest.ask(host, o, c, "USD", 0, o.control());
            return o.context().budget().used();
        }
    }

    @Test
    void anIdleBookWithinTheGraceGivesWayToTheNextCurrencyBook() throws Exception {
        long held = usdHeld();
        long limit = NEED + held / 2;                                   // USD held + EUR's transient does not fit; EUR alone does
        KitHost host = new KitHost(KitHost.of(MarketRiskEngine.class), work.resolve("run"), new RachanaEl());
        Cases.Case c = MarketBookReservationTest.given(host, "mapped", POSITIONS, null);
        try (KitHost.Opened o = host.open(c, MarketBookReservationTest.variation(limit))) {
            MarketBookReservationTest.ask(host, o, c, "USD", 0, o.control());
            MarketSession s = (MarketSession) o.session();
            assertThat(s.built()).hasSize(1);
            assertThat(keyOf(s).currency()).as("USD is the session's opened book: evictable when idle and not asked for").isEqualTo("USD");
            assertThat(MarketBookReservationTest.ask(host, o, c, "EUR", 0, o.control()).table("headline").rows()).isPositive();
            assertThat(s.built()).as("USD was evicted for EUR, then EUR was built").hasSize(1);
            assertThat(keyOf(s).currency()).isEqualTo("EUR");
            assertThat(s.forcedEvictions()).as("counted").isEqualTo(1);
            // and USD comes back from its kept image (no build); the budget has room for it beside the idle EUR here, so nothing is evicted
            long peak = o.context().budget().peak();
            assertThat(MarketBookReservationTest.ask(host, o, c, "USD", 0, o.control()).table("headline").rows()).isPositive();
            assertThat(o.context().budget().peak()).as("a re-map, not a rebuild").isEqualTo(peak);
            assertThat(s.forcedEvictions()).as("no further eviction when the held bytes fit").isEqualTo(1);
            assertThat(s.built()).as("USD and EUR both held").hasSize(2);
        }
    }

    @Test
    void aBookInUseIsNeverEvictedAndTheRefusalStands() throws Exception {
        long held = usdHeld();
        long limit = NEED + held / 2;
        KitHost host = new KitHost(KitHost.of(MarketRiskEngine.class), work.resolve("pinned"), new RachanaEl());
        Cases.Case c = MarketBookReservationTest.given(host, "mapped", POSITIONS, null);
        try (KitHost.Opened o = host.open(c, MarketBookReservationTest.variation(limit))) {
            MarketBookReservationTest.ask(host, o, c, "USD", 0, o.control());
            MarketSession s = (MarketSession) o.session();
            MarketBooks.Key usd = s.built().iterator().next() == null ? null : keyOf(s);
            Method pin = MarketSession.class.getDeclaredMethod("pin", MarketBooks.Key.class);
            pin.setAccessible(true);
            Method enter = MarketSession.class.getDeclaredMethod("enter");
            Method leave = MarketSession.class.getDeclaredMethod("leave");
            enter.setAccessible(true);
            leave.setAccessible(true);
            enter.invoke(s);                                            // an ask in flight reads the USD book
            try {
                pin.invoke(s, usd);
                assertThatThrownBy(() -> MarketBookReservationTest.ask(host, o, c, "EUR", 0, o.control())).isInstanceOfSatisfying(EngineException.class,
                        e -> assertThat(e.code()).as("the host's budget refusal (the server answers 503 DRS-1022)").isEqualTo("ENG-5002"));
                assertThat(s.built()).as("the book in use stays").hasSize(1);
            } finally {
                leave.invoke(s);
            }
            assertThat(MarketBookReservationTest.ask(host, o, c, "EUR", 0, o.control()).table("headline").rows()).as("idle again: evictable").isPositive();
        }
    }

    /**
     * USD, EUR, then USD again in the mapped tier, both books' images already kept (a restart, or an earlier session), with both held books
     * over the ceiling together: every return reserves the held bytes of a found image and evicts the idle other book for them; none is refused.
     */
    @Test
    void theReturnTripInTheMappedTierEvictsTheIdleBookInsteadOfBeingRefused() throws Exception {
        long held = usdHeld();
        long limit = held * 3 / 2;
        KitHost host = new KitHost(KitHost.of(MarketRiskEngine.class), work.resolve("trip"), new RachanaEl());
        Cases.Case c = MarketBookReservationTest.given(host, "mapped", POSITIONS, null);
        try (KitHost.Opened warm = host.open(c, MarketBookReservationTest.variation(768L << 20))) {      // writes both kept images
            MarketBookReservationTest.ask(host, warm, c, "USD", 0, warm.control());
            MarketBookReservationTest.ask(host, warm, c, "EUR", 0, warm.control());
        }
        try (KitHost.Opened o = host.open(c, MarketBookReservationTest.variation(limit))) {
            MarketBookReservationTest.ask(host, o, c, "USD", 0, o.control());
            MarketSession s = (MarketSession) o.session();
            assertThat(MarketBookReservationTest.ask(host, o, c, "EUR", 0, o.control()).table("headline").rows()).isPositive();
            assertThat(keyOf(s).currency()).as("USD gave way for EUR").isEqualTo("EUR");
            assertThat(o.context().budget().used() * 2).as("two held books do not fit together under the ceiling").isGreaterThan(limit);
            long peak = o.context().budget().peak();
            assertThat(MarketBookReservationTest.ask(host, o, c, "USD", 0, o.control()).table("headline").rows()).isPositive();
            assertThat(keyOf(s).currency()).as("EUR was evicted for the USD return").isEqualTo("USD");
            assertThat(s.built()).hasSize(1);
            assertThat(s.forcedEvictions()).as("USD for EUR, then EUR for USD").isEqualTo(2);
            assertThat(o.context().budget().peak()).as("re-mapped, not rebuilt: no transient reserved").isLessThanOrEqualTo(Math.max(peak, limit));
            assertThat(o.context().budget().peak()).isLessThan(NEED);
        }
    }

    /** A real ask parked inside holds its pin: the EUR ask is refused (DRS-1022), USD stays; released, the ask finishes and EUR is built. */
    @Test
    void aBookAReallyAskingAskReadsIsNeverEvicted() throws Exception {
        long held = usdHeld();
        long limit = NEED + held / 2;
        KitHost host = new KitHost(KitHost.of(MarketRiskEngine.class), work.resolve("parked"), new RachanaEl());
        Cases.Case c = MarketBookReservationTest.given(host, "mapped", POSITIONS, null);
        try (KitHost.Opened o = host.open(c, MarketBookReservationTest.variation(limit))) {
            MarketBookReservationTest.ask(host, o, c, "USD", 0, o.control());
            MarketSession s = (MarketSession) o.session();
            MarketBooks.Key usd = keyOf(s);
            java.lang.reflect.Field pf = MarketSession.class.getDeclaredField("pins");
            pf.setAccessible(true);
            java.util.Map<?, ?> pins = (java.util.Map<?, ?>) pf.get(s);
            java.util.concurrent.CountDownLatch parked = new java.util.concurrent.CountDownLatch(1);
            java.util.concurrent.CountDownLatch release = new java.util.concurrent.CountDownLatch(1);
            com.ash.drishtiplatform.api.engine.Control real = o.control();
            com.ash.drishtiplatform.api.engine.Control parking = (com.ash.drishtiplatform.api.engine.Control) java.lang.reflect.Proxy.newProxyInstance(getClass().getClassLoader(),
                    new Class<?>[] {com.ash.drishtiplatform.api.engine.Control.class}, (proxy, m, args) -> {
                        if (m.getName().equals("check") && pins.containsKey(usd) && parked.getCount() > 0) {
                            parked.countDown();                         // inside the ask, after it pinned its book
                            release.await();
                        }
                        try {
                            return m.invoke(real, args);
                        } catch (java.lang.reflect.InvocationTargetException e) {
                            throw e.getCause();
                        }
                    });
            Throwable[] failed = {null};
            Thread t = new Thread(() -> {
                try {
                    askTwice(host, o, c, parking);
                } catch (Throwable e) {
                    failed[0] = e;
                }
            });
            t.start();
            try {
                assertThat(parked.await(30, java.util.concurrent.TimeUnit.SECONDS)).as("the USD ask is parked, holding its pin").isTrue();
                assertThatThrownBy(() -> MarketBookReservationTest.ask(host, o, c, "EUR", 0, o.control()))
                        .isInstanceOfSatisfying(EngineException.class, e -> assertThat(e.code()).as("the host's budget refusal (the server answers 503 DRS-1022)").isEqualTo("ENG-5002"));
                assertThat(s.built()).as("the book a real ask reads stays").hasSize(1);
                assertThat(keyOf(s).currency()).isEqualTo("USD");
                assertThat(s.forcedEvictions()).isZero();
            } finally {
                release.countDown();
                t.join(30_000);
            }
            assertThat(failed[0]).as("the parked ask finished").isNull();
            assertThat(MarketBookReservationTest.ask(host, o, c, "EUR", 0, o.control()).table("headline").rows()).as("idle again").isPositive();
        }
    }

    /** A host-pressure trim closes idle books beyond the grace, never one an ask in flight reads. */
    @Test
    void aTrimSparesAPinnedBook() throws Exception {
        KitHost host = new KitHost(KitHost.of(MarketRiskEngine.class), work.resolve("trim"), new RachanaEl());
        Cases.Case c = MarketBookReservationTest.given(host, "mapped", POSITIONS, null);
        try (KitHost.Opened o = host.open(c, MarketBookReservationTest.variation(768L << 20))) {
            MarketBookReservationTest.ask(host, o, c, "USD", 0, o.control());      // the opened book: a trim never closes it
            MarketBookReservationTest.ask(host, o, c, "EUR", 0, o.control());
            MarketSession s = (MarketSession) o.session();
            assertThat(s.built()).hasSize(2);
            s.bookGrace(java.time.Duration.ZERO);
            MarketBooks.Key eur = null;
            for (java.util.Map.Entry<MarketBooks.Key, ?> e : booksOf(s).entrySet()) {
                if (e.getKey().currency().equals("EUR")) {
                    eur = e.getKey();
                }
            }
            Method pin = MarketSession.class.getDeclaredMethod("pin", MarketBooks.Key.class);
            Method enter = MarketSession.class.getDeclaredMethod("enter");
            Method leave = MarketSession.class.getDeclaredMethod("leave");
            pin.setAccessible(true);
            enter.setAccessible(true);
            leave.setAccessible(true);
            enter.invoke(s);
            try {
                pin.invoke(s, eur);
                s.trim(Long.MAX_VALUE);
                assertThat(s.built()).as("the pinned EUR book survives the trim").hasSize(2);
            } finally {
                leave.invoke(s);
            }
            s.trim(Long.MAX_VALUE);
            assertThat(s.built()).as("unpinned, the trim closes it (the opened USD book stays)").hasSize(1);
        }
    }

    @SuppressWarnings("unchecked")
    private static java.util.Map<MarketBooks.Key, ?> booksOf(MarketSession s) throws Exception {
        java.lang.reflect.Field f = MarketSession.class.getDeclaredField("books");
        f.setAccessible(true);
        return (java.util.Map<MarketBooks.Key, ?>) f.get(s);
    }

    /** An ask of two outputs: the engine checks the control before each, the second time after the first has pinned and read its book. */
    private static void askTwice(KitHost host, KitHost.Opened o, Cases.Case c, com.ash.drishtiplatform.api.engine.Control control) throws Exception {
        Cases.Case asked = new Cases.Case(c.suite(), c.engine(), null, c.id(), c.source(), false, c.given(),
                new Cases.Ask(java.util.List.of("headline", "headline"), java.util.Map.of("scenario-set", "", "window", 0, "currency", "USD"), "all", 0),
                c.expect(), null, java.util.List.of(), c.laws(), null);
        var r = KitHost.request(host.descriptor(), asked, MarketBookReservationTest.variation(0));
        host.within(() -> o.session().ask(r, control));
    }

    private static MarketBooks.Key keyOf(MarketSession s) throws Exception {
        java.lang.reflect.Field f = MarketSession.class.getDeclaredField("books");
        f.setAccessible(true);
        return ((java.util.Map<MarketBooks.Key, ?>) f.get(s)).keySet().iterator().next();
    }
}
