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
package com.ash.drishtiplatform.risk.market.calc;

import com.ash.drishtiplatform.quant.var.VarCalc;
import com.ash.drishtiplatform.risk.kernel.vector.SumPool;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.ash.drishtiplatform.risk.kernel.vector.OrdinalSet;
import com.ash.drishtiplatform.risk.kernel.vector.ParallelSums;
import com.ash.drishtiplatform.risk.kernel.vector.VectorStore;
import java.util.List;
import java.util.Random;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

/**
 * The hot layout (VAR_GUIDE.md section 26): a date written part by part and read back from the parts (a host's kept image) answers like
 * the same date on the heap. Node figures are the same to the bit (the aggregates are float64 in both); any other scope is within the
 * float32 bound {@link #bound}: each stored value is rounded once to float32 (relative error at most 2^-24), sums are float64, and VaR and
 * ES are order statistics (moving every scenario by at most E moves them by at most E).
 */
class VarHotFileTest {

    static final SyntheticBank BANK = new SyntheticBank(2, 3, 4, 600, 3);       // 24 books, 600 positions, 1,800 trades
    static ParallelSums sums;
    static VarBook heap;
    static VarBook mapped;
    static double bound;

    @BeforeAll
    static void load() {
        sums = SumPool.of(4, 64);
        heap = BANK.build(42, sums, Long.MAX_VALUE);
        mapped = BANK.buildImaged(42, sums, Long.MAX_VALUE);
        bound = bound(heap);
    }

    @AfterAll
    static void close() {
        mapped.close();
        sums.close();
    }

    /** E = 2^-24 x the largest, over scenarios, of the sum of every trade's absolute P&amp;L: no scope's sum can be off by more. */
    static double bound(VarBook b) {
        double worst = 0;
        double[] row = new double[b.width()];
        double[] gross = new double[b.width()];
        for (int o = 0; o < b.tradeCount(); o++) {
            b.store().copy(o, row);
            for (int j = 0; j < row.length; j++) {
                gross[j] += Math.abs(row[j]);
            }
        }
        for (double g : gross) {
            worst = Math.max(worst, g);
        }
        return worst * Math.pow(2, -24) + 1e-6;
    }

    @Test
    void theMappedDateHasTheSameTradesPositionsNodesAndAggregates() {
        assertThat(heap.tier()).isEqualTo("heap");
        assertThat(mapped.tradeCount()).isEqualTo(heap.tradeCount());
        assertThat(mapped.positionCount()).isEqualTo(heap.positionCount());
        for (int o = 0; o < heap.tradeCount(); o++) {
            assertThat(mapped.tradeId(o)).isEqualTo(heap.tradeId(o));
            assertThat(mapped.positionOf(o)).isEqualTo(heap.positionOf(o));
        }
        for (String col : VarBook.POSITION_TEXTS) {
            for (int p = 0; p < heap.positionCount(); p += 37) {
                assertThat(mapped.positions().text(col, p)).as(col).isEqualTo(heap.positions().text(col, p));
            }
        }
        assertThat(mapped.nodes().keySet()).containsExactlyElementsOf(heap.nodes().keySet());
        for (VarBook.Node n : heap.nodes().values()) {
            VarBook.Node m = mapped.node(n.id());
            assertThat(m.members()).isEqualTo(n.members());
            assertThat(m.children()).isEqualTo(n.children());
            assertThat(mapped.aggregate(n.id())).as(n.id()).containsExactly(heap.aggregate(n.id()));   // float64, to the bit
        }
        assertThat(mapped.scenarioDates()).isEqualTo(heap.scenarioDates());
        assertThat(mapped.vectorBytes()).isLessThan(heap.vectorBytes());          // float32 positions (+ the trades of fungible ones)
    }

    @Test
    void everyScopeIsWithinTheFloat32BoundAndNodesAreExact() {
        VarCalc calc = VarCalc.defaults();
        ScopeResolver hr = new ScopeResolver(heap, VarBookTest.defs());
        ScopeResolver mr = new ScopeResolver(mapped, VarBookTest.defs());
        double worstVar = 0;
        for (String s : List.of("BANK", "DESK:DESK-0-1", "LE:LE-1", "DESK:DESK-0-1 - TRD:T-3,T-4", "BOOK:BOOK-1-2-3 + POS:POS-5,POS-6",
                "WHERE:CURRENCY == 'EUR' and DIRECTION == 'SHORT'", "TRD:T-7,T-8,T-100", "POS:POS-1", "BANK - DESK:DESK-1-2")) {
            OrdinalSet set = hr.resolve(s).set();
            assertThat(mr.resolve(s).set()).as(s).isEqualTo(set);
            VarCalc.Measures a = calc.measures(heap.vector(set, sums));
            VarCalc.Measures b = calc.measures(mapped.vector(set, sums));
            assertThat(Math.abs(a.var() - b.var())).as("VaR of " + s).isLessThanOrEqualTo(bound);
            assertThat(Math.abs(a.es() - b.es())).as("ES of " + s).isLessThanOrEqualTo(bound);
            worstVar = Math.max(worstVar, Math.abs(a.var() - b.var()));
        }
        for (VarBook.Node n : heap.nodes().values()) {                 // a node is its aggregate: the same as the lake's
            assertThat(calc.measures(mapped.vector(n.members(), sums)).var()).isEqualTo(calc.measures(heap.vector(n.members(), sums)).var());
        }
        Random r = new Random(3);
        for (int k = 0; k < 30; k++) {
            OrdinalSet.Builder b = new OrdinalSet.Builder();
            for (int i = r.nextInt(900); i > 0; i--) {
                b.add(r.nextInt(1800));
            }
            OrdinalSet set = b.build();
            double[] hv = heap.vector(set, sums);
            double[] mv = mapped.vector(set, sums);
            for (int j = 0; j < hv.length; j++) {
                assertThat(Math.abs(hv[j] - mv[j])).isLessThanOrEqualTo(bound);
            }
        }
        System.out.printf("float32 hot copy: bound %.3f, largest VaR difference %.3f on the synthetic bank%n", bound, worstVar);
    }

    /**
     * R2_CUT_PLAN MC-12: the engine's book with float32 rows ({@link VarBook#withFloat32Rows}) reads what a host's hot file holds, in the
     * same order: every position, trade, scope and node to the raw bit, at 1 and 4 threads.
     */
    @Test
    void aHeapBookWithFloat32RowsIsTheMappedBookToTheBit() {
        VarBook f32 = heap.withFloat32Rows();
        assertThat(f32.withFloat32Rows()).isSameAs(f32);
        assertThat(mapped.withFloat32Rows()).isSameAs(mapped);
        for (int p = 0; p < heap.positionCount(); p++) {
            assertThat(f32.positionVector(p)).as("position " + p).containsExactly(mapped.positionVector(p));
        }
        for (int o = 0; o < heap.tradeCount(); o++) {
            assertThat(f32.tradeVector(o)).as("trade " + o).containsExactly(mapped.tradeVector(o));
        }
        ScopeResolver fr = new ScopeResolver(f32, VarBookTest.defs());
        ScopeResolver mr = new ScopeResolver(mapped, VarBookTest.defs());
        Random r = new Random(5);
        try (ParallelSums one = SumPool.of(1, 64)) {
            for (String s : List.of("BANK", "DESK:DESK-0-1", "LE:LE-1", "DESK:DESK-0-1 - TRD:T-3,T-4", "BOOK:BOOK-1-2-3 + POS:POS-5,POS-6",
                    "WHERE:CURRENCY == 'EUR' and DIRECTION == 'SHORT'", "TRD:T-7,T-8,T-100", "POS:POS-1", "BANK - DESK:DESK-1-2")) {
                OrdinalSet set = fr.resolve(s).set();
                assertThat(f32.vector(set, sums)).as(s).containsExactly(mapped.vector(mr.resolve(s).set(), sums));
                assertThat(f32.vector(set, one)).as(s + " (1 thread)").containsExactly(mapped.vector(set, sums));
            }
            for (int k = 0; k < 30; k++) {
                OrdinalSet.Builder b = new OrdinalSet.Builder();
                for (int i = r.nextInt(1800); i > 0; i--) {
                    b.add(r.nextInt(1800));
                }
                OrdinalSet set = b.build();
                assertThat(f32.vector(set, sums)).containsExactly(mapped.vector(set, sums));
            }
        }
        for (VarBook.Node n : heap.nodes().values()) {
            assertThat(f32.vector(n.members(), sums)).as(n.id()).containsExactly(mapped.vector(n.members(), sums));
        }
    }

    /**
     * ENGINE_SPEC 18 rule 8 (kept images): the hot layout written part by part ({@link VarHotFile#write(VarHotFile.Sink, VarBook, String)})
     * and read back from the parts ({@link VarHotFile#open(VarHotFile.Parts, long)}: the matrices read in place, as a host's image serves
     * them) is the float32 book the engine would build itself, to the bit: every position, trade and node, every aggregate, 30 random sets.
     */
    @Test
    void theHotLayoutWrittenToPartsAndReadBackIsTheFloat32BookToTheBit() {
        VarBook image = SyntheticBank.image(heap, "{}");
        VarBook built = heap.withFloat32Rows();
        assertThat(image.tradeCount()).isEqualTo(built.tradeCount());
        assertThat(image.nodes().keySet()).containsExactlyElementsOf(built.nodes().keySet());
        for (int p = 0; p < built.positionCount(); p++) {
            assertThat(image.positionId(p)).isEqualTo(built.positionId(p));
            assertThat(image.positionVector(p)).as("position " + p).containsExactly(built.positionVector(p));
        }
        for (int o = 0; o < built.tradeCount(); o++) {
            assertThat(image.tradeId(o)).isEqualTo(built.tradeId(o));
            assertThat(image.tradeVector(o)).as("trade " + o).containsExactly(built.tradeVector(o));
        }
        for (VarBook.Node n : built.nodes().values()) {
            assertThat(image.aggregate(n.id())).as(n.id() + " aggregate").containsExactly(built.aggregate(n.id()));
            assertThat(image.vector(n.members(), sums)).as(n.id()).containsExactly(built.vector(n.members(), sums));
        }
        Random r = new Random(7);
        for (int k = 0; k < 30; k++) {
            OrdinalSet.Builder b = new OrdinalSet.Builder();
            for (int i = r.nextInt(1800); i > 0; i--) {
                b.add(r.nextInt(1800));
            }
            OrdinalSet set = b.build();
            assertThat(image.vector(set, sums)).containsExactly(built.vector(set, sums));
        }
        assertThat(image.vectorBytes()).isEqualTo(built.vectorBytes());
    }

    /** The float64 form of the kept rows is the reference: positions and trades to the bit of the heap book, sums and VaR within float64. */
    @Test
    void theFloat64FormOfTheKeptRowsIsTheHeapBook() {
        VarBook image = SyntheticBank.image(heap, "{}", com.ash.drishtiplatform.risk.kernel.vector.MappedMatrix.Type.FLOAT64);
        for (int p = 0; p < heap.positionCount(); p++) {
            assertThat(image.positionVector(p)).as("position " + p).containsExactly(heap.positionVector(p));
        }
        for (int o = 0; o < heap.tradeCount(); o++) {
            double[] want = java.util.Arrays.stream(heap.tradeVector(o)).map(v -> v + 0.0).toArray();   // a position's row is a sum: no -0.0
            assertThat(java.util.Arrays.stream(image.tradeVector(o)).map(v -> v + 0.0).toArray()).as("trade " + o).containsExactly(want);
        }
        for (VarBook.Node n : heap.nodes().values()) {
            assertThat(image.aggregate(n.id())).as(n.id()).containsExactly(heap.aggregate(n.id()));
            double[] a = heap.vector(n.members(), sums);
            double[] b = image.vector(n.members(), sums);
            for (int j = 0; j < a.length; j++) {
                assertThat(b[j]).as(n.id()).isCloseTo(a[j], org.assertj.core.data.Offset.offset(1e-12 * (1 + Math.abs(a[j])) * 1_000));
            }
        }
        assertThat(image.vectorBytes()).isEqualTo(2 * SyntheticBank.image(heap, "{}").vectorBytes());
    }

    @Test
    void aTradeAndAPositionReadTheirOwnRows() {
        for (int p = 0; p < heap.positionCount(); p += 11) {
            double[] h = heap.positionVector(p);
            double[] m = mapped.positionVector(p);
            for (int j = 0; j < h.length; j++) {
                assertThat(m[j]).isEqualTo((double) (float) h[j]);          // the float32 of the float64 sum, nothing more
            }
        }
        for (int o = 0; o < heap.tradeCount(); o += 13) {
            double[] h = heap.tradeVector(o);
            double[] m = mapped.tradeVector(o);
            for (int j = 0; j < h.length; j++) {
                assertThat(m[j]).isEqualTo((double) (float) h[j]);
            }
        }
    }

    @Test
    void theBudgetIsRefusedWhenTheRowsDoNotFit() {
        long rowBytes = 509L * Float.BYTES;
        assertThatThrownBy(() -> BANK.build(1, sums, rowBytes * 100)).isInstanceOf(VectorStore.BudgetExceeded.class)
                .hasMessageContaining("drishti.var.memory-budget-mb");
    }
}
