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
package com.ash.risk.market.engine;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.ash.engine.EngineException;
import com.ash.engine.tck.Cases;
import com.ash.engine.tck.KitHost;
import com.ash.engine.tck.RachanaEl;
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
    static final long NEED = 16L * MarketBookReservationTest.MB + 16L * MarketBookReservationTest.SCENARIOS * POSITIONS;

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
            // and USD comes back from its kept image (no build), evicting the idle EUR in turn
            long peak = o.context().budget().peak();
            assertThat(MarketBookReservationTest.ask(host, o, c, "USD", 0, o.control()).table("headline").rows()).isPositive();
            assertThat(o.context().budget().peak()).as("a re-map, not a rebuild").isEqualTo(peak);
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
                assertThatThrownBy(() -> MarketBookReservationTest.ask(host, o, c, "EUR", 0, o.control())).isInstanceOf(EngineException.class);
                assertThat(s.built()).as("the book in use stays").hasSize(1);
            } finally {
                leave.invoke(s);
            }
            assertThat(MarketBookReservationTest.ask(host, o, c, "EUR", 0, o.control()).table("headline").rows()).as("idle again: evictable").isPositive();
        }
    }

    private static MarketBooks.Key keyOf(MarketSession s) throws Exception {
        java.lang.reflect.Field f = MarketSession.class.getDeclaredField("books");
        f.setAccessible(true);
        return ((java.util.Map<MarketBooks.Key, ?>) f.get(s)).keySet().iterator().next();
    }
}
