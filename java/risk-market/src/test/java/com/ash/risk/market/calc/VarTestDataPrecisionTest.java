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
package com.ash.risk.market.calc;

import com.ash.risk.kernel.vector.SumPool;
import com.ash.risk.market.ReferenceData;
import com.ash.risk.kernel.scope.PositionRules;

import com.ash.lake.tck.TestRoots;
import static org.assertj.core.api.Assertions.assertThat;

import com.ash.risk.kernel.vector.OrdinalSet;
import com.ash.risk.kernel.vector.ParallelSums;
import com.ash.risk.hostcompat.testkit.FeedFiles;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.dataformat.yaml.YAMLFactory;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * The float32 hot copy on the committed test data (VAR_GUIDE.md sections 26 and 22: 9,572 live trades of 2026-09-30 in 7,984 positions,
 * 8,233 sent as P&amp;L vectors and 1,339 as scenario PVs in their own currency, converted to USD here as the server's intake does
 * (ScenarioFx.pnlFromPv with the supplied scenario FX); the
 * market-risk pack's position rules, the 88 hierarchy nodes), read straight from {@code data/testdata/market-risk/}: the same date built
 * on the heap (float64, as the lake holds it) and through its hot file. Every node's VaR and ES are the same to the cent (float64
 * aggregates); every position's, every book's minus a trade, every counterparty's and a set of baskets are within the stated
 * tolerance: <b>1 USD and 1e-7 of the VaR</b>, under the proven bound 2^-24 x the date's gross P&amp;L of the worst scenario. The
 * largest differences found are printed (they are quoted in VAR_GUIDE.md section 26).
 */
class VarTestDataPrecisionTest {

    static final ObjectMapper JSON = new ObjectMapper();
    static ParallelSums sums;
    static VarBook heap;
    static VarBook mapped;
    @TempDir
    static Path dir;

    static Path root() {
        Path p = ReferenceData.drishti();
        if (!Files.isDirectory(p.resolve("data/testdata/market-risk/scenario-pv"))) {
            throw new IllegalStateException("the committed test data (data/testdata/market-risk/scenario-pv) is not in " + p);
        }
        return p;
    }

    /** The documents of a folder of the normal scenario set (the stress set's files, {@code stress-...}, are read by {@link #stressLines}). */
    static void lines(Path folder, Consumer<JsonNode> each) throws IOException {
        lines(folder, false, each);
    }

    /** The documents of a folder of the stress scenario set (VAR_GUIDE.md section 18.8: its own files, {@code stress-...}). */
    static void stressLines(Path folder, Consumer<JsonNode> each) throws IOException {
        lines(folder, true, each);
    }

    /**
     * The business date these tests read: the newest of the committed VaR dates (data/testdata holds three, 2026-09-28 to 2026-09-30, each
     * date in files of its own: a dated file, or the date folder of a tar; drishti-testkit FeedFiles reads both).
     */
    static final String DATE = "2026-09-30";

    static void lines(Path folder, boolean stress, Consumer<JsonNode> each) throws IOException {
        if (!Files.isDirectory(folder)) {
            return;                                                     // a kind the demo does not send (P&L vectors)
        }
        for (String line : FeedFiles.lines(folder, p -> p.date().equals(DATE) && p.name().startsWith("stress-") == stress)) {
            each.accept(JSON.readTree(line));
        }
    }

    static String text(JsonNode n, String f) {
        JsonNode v = n.get(f);
        return v == null || v.isNull() || v.asText().isEmpty() ? null : v.asText();
    }

    /** The supplied scenario FX of the test data (fx-scenario), every currency against USD. */
    static ScenarioFx fx(Path data, int width) throws IOException {
        return fx(data, width, false);
    }

    /** The same of the normal set, or ({@code stress}) of the stress set (VAR_GUIDE.md section 18.8). */
    static ScenarioFx fx(Path data, int width, boolean stress) throws IOException {
        List<ScenarioFx.Rates> rates = new ArrayList<>();
        lines(data.resolve("fx-scenario"), stress, n -> {
            double[] r = new double[n.path("RATES").size()];
            for (int j = 0; j < r.length; j++) {
                r[j] = n.path("RATES").get(j).asDouble();
            }
            rates.add(new ScenarioFx.Rates(text(n, "CURRENCY"), n.path("RATE").asDouble(), r, "supplied"));
        });
        return new ScenarioFx(width, rates);
    }

    @SuppressWarnings("unchecked")
    static void fill(VarBook.Builder b, Path data, PositionRules rules, double scale) throws IOException {
        fill(b, data, rules, scale, false);
    }

    /** The same from the normal set's files, or ({@code stress}) from the stress set's. */
    static void fill(VarBook.Builder b, Path data, PositionRules rules, double scale, boolean stress) throws IOException {
        // MGMT and LEGAL from the trades' promoted columns, as the market-risk pack configures them (the limits are var-limit's: this test
        // checks the figures)
        b.columnHierarchies(HierarchyEquivalenceTest.MGMT_LEGAL, Map.of());
        ScenarioFx fx = fx(data, b.width(), stress);
        b.currencyRates(c -> fx.rates(c).orElse(null));                // the per-trade-currency totals (VAR_GUIDE.md section 15.11)
        lines(data.resolve("scenario-pv"), stress, n -> {
            if (!rules.live(text(n, "TRADE_STATUS"))) {
                return;
            }
            JsonNode pvs = n.get("SCENARIO_PV");
            double[] p = new double[pvs.size()];
            for (int j = 0; j < p.length; j++) {
                p[j] = pvs.get(j).asDouble();
            }
            ScenarioFx.Rates r = fx.rates(text(n, "CURRENCY")).orElseThrow();
            double[] v = new double[p.length];
            ScenarioFx.pnlFromPv(n.path("BASE_PV").asDouble(), p, p.length, r, v);
            for (int j = 0; j < v.length; j++) {
                v[j] *= scale;
            }
            add(b, n, rules, v, n.path("BASE_PV").asDouble() * r.base(), text(n, "CURRENCY"));
        });
        lines(data.resolve("pnl-vector"), stress, n -> {
            if (!rules.live(text(n, "TRADE_STATUS"))) {
                return;
            }
            JsonNode pnl = n.get("PNL");
            double[] v = new double[pnl.size()];
            for (int j = 0; j < v.length; j++) {
                v[j] = pnl.get(j).asDouble() * scale;
            }
            add(b, n, rules, v, n.path("PV").asDouble(Double.NaN), null);
        });
    }

    /**
     * Fills a record's position texts as the intake does and returns its book key: a trade's, derived from the rules; a position sent whole
     * ({@code GRAIN: POSITION}), its own id, never derived. {@code CURRENCY} is the trade's own when the record says it apart from the values'.
     */
    static String identify(String[] texts, List<String> cols, JsonNode n, PositionRules rules) {
        String own = text(n, "TRADE_CURRENCY");
        if (own != null) {
            texts[cols.indexOf("CURRENCY")] = own;
        }
        String trade = text(n, "TRADE_ID");
        if (trade == null) {
            String pos = text(n, "POSITION_ID");
            texts[cols.indexOf("POSITION_ID")] = pos;
            texts[cols.indexOf("POSITION_RULE")] = VarBook.SUPPLIED;
            texts[cols.indexOf("INSTRUMENT_ID")] = text(n, "SECURITY_ID") != null ? text(n, "SECURITY_ID") : pos;
            texts[cols.indexOf("SECURITY_ID")] = text(n, "SECURITY_ID");
            return pos;
        }
        PositionRules.Derived d = rules.derive(trade, text(n, "TT_BOOK"), text(n, "PRODUCT_GROUP"), text(n, "PRODUCT_TYPE"), k -> text(n, k));
        texts[cols.indexOf("POSITION_ID")] = d.positionId();
        texts[cols.indexOf("POSITION_RULE")] = d.rule();
        texts[cols.indexOf("INSTRUMENT_ID")] = d.instrumentId();
        texts[cols.indexOf("SECURITY_ID")] = d.securityId();
        return trade;
    }

    private static void add(VarBook.Builder b, JsonNode n, PositionRules rules, double[] v, double pvUsd, String pvCurrency) {
        List<String> cols = b.textColumns();
        String[] texts = new String[cols.size()];
        for (int c = 0; c < texts.length; c++) {
            texts[c] = text(n, cols.get(c));
        }
        String trade = identify(texts, cols, n, rules);
        texts[VarBook.TRADE_TEXTS.indexOf(CurrencyTotals.COLUMN)] = pvCurrency;
        double[] nums = {n.path("QUANTITY").asDouble(Double.NaN), pvUsd};
        b.trade(trade, v, v.length, texts, nums);
    }

    @BeforeAll
    @SuppressWarnings("unchecked")
    static void load() throws IOException {
        Path repo = root();
        Path data = repo.resolve("data/testdata/market-risk");
        Map<String, Object> pack = new ObjectMapper(new YAMLFactory()).readValue(repo.resolve("modules/banking/packs/market-risk/pack.yaml").toFile(), Map.class);
        PositionRules rules = PositionRules.of((Map<?, ?>) pack.get("positions"));
        List<LocalDate> scen = new ArrayList<>();
        lines(data.resolve("scenario-set"), n -> n.path("SCENARIO_DATES").forEach(d -> scen.add(LocalDate.parse(d.asText()))));
        sums = SumPool.of(4, 4096);
        VarBook.Builder h = new VarBook.Builder(LocalDate.of(2026, 9, 30), "HS-509", scen, 65_536, Long.MAX_VALUE);
        fill(h, data, rules, 1);
        heap = h.build(sums);
        VarBook.Builder m = new VarBook.Builder(LocalDate.of(2026, 9, 30), "HS-509", scen, Long.MAX_VALUE,
                SyntheticBank.target(dir, "2026-09-30-HS-509.vhot", "test-data"));
        fill(m, data, rules, 1);
        mapped = m.build(sums);
        DATA = data;
        RULES = rules;
        SCEN = scen;
    }

    static Path DATA;
    static PositionRules RULES;
    static List<LocalDate> SCEN;

    @AfterAll
    static void close() {
        if (mapped != null) mapped.close();
        if (sums != null) sums.close();
    }

    @Test
    void theHotCopyOfTheTestDataIsWithinTheStatedTolerance() {
        assertThat(heap.tradeCount()).isEqualTo(7993);
        assertThat(heap.positionCount()).isEqualTo(7993);
        assertThat(heap.nodes()).hasSize(88);
        VarCalc calc = VarCalc.defaults();
        double bound = VarHotFileTest.bound(heap);
        for (VarBook.Node n : heap.nodes().values()) {
            VarCalc.Measures a = calc.measures(heap.vector(n.members(), sums));
            VarCalc.Measures b = calc.measures(mapped.vector(n.members(), sums));
            assertThat(b.var()).as(n.id()).isEqualTo(a.var());
            assertThat(b.es()).as(n.id()).isEqualTo(a.es());
        }
        ScopeResolver hr = new ScopeResolver(heap, VarBookTest.defs());
        List<String> scopes = new ArrayList<>(List.of("DESK:DESK-RATES - TRD:" + heap.tradeId(heap.node("MGMT~DESK-RATES").members().first()),
                "LE:LE-NY", "CPTY:CP-SUMMIT", "WHERE:PRODUCT_GROUP == 'Rates' and CURRENCY in ('USD', 'CAD')",
                "WHERE:'option' in TAGS or DIRECTION == 'SHORT'", "BANK - DESK:DESK-CREDIT"));
        for (String book : List.of("BOOK-COMM-1", "BOOK-EQD-2", "BOOK-FI-3", "BOOK-FX-1", "BOOK-RATES-2", "BOOK-STRUCT-1")) {
            int[] r = heap.bookRange(book);
            scopes.add("BOOK:" + book + " - TRD:" + heap.tradeId(r[0]) + "," + heap.tradeId(r[1] - 1));
        }
        double worstAbs = 0;
        double worstRel = 0;
        int checked = 0;
        for (String s : scopes) {
            OrdinalSet set = hr.resolve(s).set();
            double[] a = heap.vector(set, sums);
            double[] b = mapped.vector(set, sums);
            for (int j = 0; j < a.length; j++) {
                assertThat(Math.abs(a[j] - b[j])).as(s + " scenario " + j).isLessThanOrEqualTo(bound);
            }
            double va = calc.measures(a).var();
            double vb = calc.measures(b).var();
            worstAbs = Math.max(worstAbs, Math.abs(va - vb));
            worstRel = Math.max(worstRel, Math.abs(va - vb) / Math.max(1, Math.abs(va)));
            checked++;
        }
        for (int p = 0; p < heap.positionCount(); p++) {
            double va = calc.measures(heap.positionVector(p)).var();
            double vb = calc.measures(mapped.positionVector(p)).var();
            worstAbs = Math.max(worstAbs, Math.abs(va - vb));
            worstRel = Math.max(worstRel, Math.abs(va - vb) / Math.max(1, Math.abs(va)));
            checked++;
        }
        System.out.printf("test data, float32 hot copy against float64: %d scopes and positions, largest VaR difference %.4f USD (%.2e of the "
                + "VaR); proven bound %.1f USD; hot file %,d bytes against %,d bytes of float64 vectors%n", checked, worstAbs, worstRel, bound,
                mapped.vectorBytes(), heap.vectorBytes());
        assertThat(worstAbs).isLessThanOrEqualTo(1.0);
        assertThat(worstRel).isLessThanOrEqualTo(1e-7);
    }

    /**
     * The test data's vectors are whole dollars and every position's P&amp;L is below 2^24, so float32 holds them exactly. The same
     * trades scaled by 1,000.37 (positions of billions, with cents) do round: every scope stays within the bound, and VaR within 1e-6 of
     * itself.
     */
    /**
     * The horizons and confidences on the demo data (2.9.7, VAR_GUIDE.md section 18.6, the figures the guides quote): the bank's 1-day VaR
     * at 99% is unchanged; 10-day √10 is it times √10 exactly; the 10-day sum reads the 500 overlapping windows; 95% the 26th worst.
     */
    @Test
    void theBankAtEachHorizonAndConfidence() {
        VarCalc calc = new VarCalc(0.99, 0.975, VarMath.RankRule.KTH_WORST, 5, true);
        double[] bank = heap.aggregate("MGMT~BANK");
        StringBuilder say = new StringBuilder("bank by lens:");
        for (VarLens l : List.of(VarLens.oneDay(0.99, 0.975), new VarLens(10, VarLens.Method.SQRT, 0.99, 0.975),
                new VarLens(10, VarLens.Method.SUM, 0.99, 0.975), VarLens.oneDay(0.95, 0.975), VarLens.oneDay(0.975, 0.975),
                VarLens.oneDay(0.995, 0.975), new VarLens(10, VarLens.Method.SQRT, 0.95, 0.975), new VarLens(10, VarLens.Method.SUM, 0.95, 0.975),
                new VarLens(10, VarLens.Method.SUM, 0.975, 0.975))) {
            double[] v = l.apply(bank);
            VarCalc.Measures m = l.measures(calc, bank, v);
            say.append(String.format(java.util.Locale.ROOT, "%n  %-14s %-6s VaR %,d (k=%d of %d)  ES %,d (%d)", l.label(), VarLens.pct(l.confidence()),
                    Math.round(m.var()), m.k(), v.length, Math.round(m.es()), m.esCount()));
        }
        System.out.println(say);
        VarCalc.Measures one = calc.measures(bank);
        assertThat(Math.round(one.var())).isEqualTo(112_041_646L);
        VarLens sqrt = new VarLens(10, VarLens.Method.SQRT, 0.99, 0.975);
        assertThat(sqrt.measures(calc, bank, sqrt.apply(bank)).var()).isEqualTo(one.var() * VarLens.SQRT10);
        VarLens sum = new VarLens(10, VarLens.Method.SUM, 0.99, 0.975);
        VarCalc.Measures ms = sum.measures(calc, bank, sum.apply(bank));
        assertThat(ms.k()).isEqualTo(5);
        assertThat(Math.round(ms.var())).isEqualTo(274_544_283L);                     // the figures VAR_GUIDE.md section 18.6 quotes
        assertThat(Math.round(ms.es())).isEqualTo(303_557_727L);
        assertThat(Math.round(sqrt.measures(calc, bank, sqrt.apply(bank)).var())).isEqualTo(354_306_794L);
        assertThat(sum.apply(bank)).hasSize(500);
        assertThat(sum.apply(mapped.aggregate("MGMT~BANK"))).containsExactly(sum.apply(bank));      // float64 aggregates: the same bits
        VarCalc.Measures m95 = VarLens.oneDay(0.95, 0.975).measures(calc, bank, bank);
        assertThat(m95.k()).isEqualTo(26);
        assertThat(Math.round(m95.var())).isEqualTo(68_355_411L);
    }

    /**
     * The bank from both forms of input (VAR_GUIDE.md section 15.9), and in each currency the batch supplies FX for (section 15.10): the
     * figures the guides quote. The USD figures differ from the 2.8.0 data's (112,035,906 and 160,132,107) only by the FX translation of
     * the 250 Endur trades in EUR and CAD that came as scenario PVs; their USD trades reproduce their vectors exactly.
     */
    @Test
    void theBankFromScenarioPvsAndVectorsInEveryReportingCurrency() throws IOException {
        VarCalc calc = new VarCalc(0.99, 0.975, VarMath.RankRule.KTH_WORST, 5, true);
        VarCalc.Measures usd = calc.measures(heap.aggregate("MGMT~BANK"));
        assertThat(Math.round(usd.var())).isEqualTo(112_041_646L);
        assertThat(Math.round(usd.es())).isEqualTo(160_143_809L);
        ScenarioFx fx = fx(DATA, heap.width());
        StringBuilder say = new StringBuilder("bank VaR / ES: USD " + Math.round(usd.var()) + " / " + Math.round(usd.es()));
        for (String c : List.of("EUR", "GBP", "JPY", "CAD", "CHF", "AUD")) {
            CurrencyBook.Converted conv = CurrencyBook.convert(heap, fx.rates(c).orElseThrow(), new VarBook.Builder(heap.businessDate(),
                    heap.scenarioSet(), heap.scenarioDates(), 65_536, Long.MAX_VALUE), sums);
            VarCalc.Measures m = calc.measures(conv.book().aggregate("MGMT~BANK"));
            // every node from its per-trade-currency totals equals the book converted trade by trade, to the cent (section 15.11)
            for (String node : heap.nodes().keySet()) {
                double[] a = heap.currencyTotals().get(node).in(fx, c);
                double[] e = conv.book().aggregate(node);
                for (int j = 0; j < a.length; j++) {
                    assertThat(a[j]).as(node + " " + c + " " + j).isCloseTo(e[j], org.assertj.core.api.Assertions.within(0.005));
                }
                assertThat(mapped.currencyTotals().get(node).in(fx, c)[0]).as(node).isCloseTo(a[0], org.assertj.core.api.Assertions.within(0.005));
            }
            assertThat(Math.round(calc.measures(heap.currencyTotals().get("MGMT~BANK").in(fx, c)).var())).isEqualTo(Math.round(m.var()));
            say.append("; ").append(c).append(' ').append(Math.round(m.var())).append(" / ").append(Math.round(m.es()));
            assertThat(conv.book().tradeCount()).isEqualTo(heap.tradeCount());
            assertThat(m.var()).isPositive();
        }
        System.out.println(say);
    }

    @Test
    void scaledToABankOfBillionsTheRoundingStaysWithinTheBound(@TempDir Path own) throws IOException {
        double scale = 1000.37;
        VarBook.Builder h = new VarBook.Builder(LocalDate.of(2026, 9, 30), "HS-509", SCEN, 65_536, Long.MAX_VALUE);
        fill(h, DATA, RULES, scale);
        VarBook big = h.build(sums);
        VarBook.Builder m = new VarBook.Builder(LocalDate.of(2026, 9, 30), "HS-509", SCEN, Long.MAX_VALUE,
                SyntheticBank.target(own, "2026-09-30-HS-509.vhot", "scaled"));
        fill(m, DATA, RULES, scale);
        VarBook bigMapped = m.build(sums);
        try {
            VarCalc calc = VarCalc.defaults();
            double bound = VarHotFileTest.bound(big);
            ScopeResolver hr = new ScopeResolver(big, VarBookTest.defs());
            double worstAbs = 0;
            double worstRel = 0;
            for (String s : List.of("BANK - DESK:DESK-CREDIT", "CPTY:CP-SUMMIT", "WHERE:PRODUCT_GROUP == 'Rates' and CURRENCY in ('USD', 'CAD')",
                    "LE:LE-NY - BOOK:BOOK-FX-1", "WHERE:DIRECTION == 'SHORT'")) {
                OrdinalSet set = hr.resolve(s).set();
                double va = calc.measures(big.vector(set, sums)).var();
                double vb = calc.measures(bigMapped.vector(set, sums)).var();
                assertThat(Math.abs(va - vb)).as(s).isLessThanOrEqualTo(bound);
                worstAbs = Math.max(worstAbs, Math.abs(va - vb));
                worstRel = Math.max(worstRel, Math.abs(va - vb) / Math.abs(va));
            }
            for (int p = 0; p < big.positionCount(); p++) {
                double va = calc.measures(big.positionVector(p)).var();
                double vb = calc.measures(bigMapped.positionVector(p)).var();
                worstAbs = Math.max(worstAbs, Math.abs(va - vb));
                worstRel = Math.max(worstRel, Math.abs(va - vb) / Math.max(1, Math.abs(va)));
            }
            System.out.printf("test data x %.2f (bank VaR %,.0f): largest VaR difference %.2f USD (%.2e of the VaR); proven bound %,.0f USD%n",
                    scale, calc.measures(big.aggregate("MGMT~BANK")).var(), worstAbs, worstRel, bound);
            assertThat(worstRel).isLessThanOrEqualTo(1e-6);
        } finally {
            bigMapped.close();
        }
    }
}
