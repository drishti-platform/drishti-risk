/*
 * Copyright (c) 2026 Ashutosh Sinha <ajsinha@gmail.com>. All rights reserved.
 * Drishti Risk. Proprietary and confidential: see the LICENSE file at the repository root.
 */
package com.ash.drishtiplatform.risk.market.calc;

import static org.assertj.core.api.Assertions.assertThat;

import com.ash.drishtiplatform.risk.kernel.vector.ParallelSums;
import com.ash.drishtiplatform.risk.kernel.vector.SumPool;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Random;
import org.junit.jupiter.api.Test;

/** A book filled a column at a time ({@link VarBook.Builder#vector}, {@link VarBook.Builder#attributes}) is the one filled a row at a time. */
class BookByColumnTest {

    private static final int N = 9_000;
    private static final int W = 5;

    @Test
    void theSameBookByRowAndByColumn() {
        Random r = new Random(3);
        String[] ids = new String[N];
        String[][] texts = new String[N][];
        double[][] numbers = new double[N][];
        double[][] vectors = new double[N][];
        for (int i = 0; i < N; i++) {
            ids[i] = "T-" + (i * 7919L % N);
            texts[i] = new String[VarBook.TRADE_TEXTS.size()];
            for (int c = 0; c < texts[i].length; c++) {
                String name = VarBook.TRADE_TEXTS.get(c);
                texts[i][c] = r.nextInt(9) == 0 ? null : name + "-" + r.nextInt("POSITION_ID".equals(name) ? 700 : 4);
            }
            numbers[i] = new double[] {r.nextInt(5) == 0 ? Double.NaN : r.nextInt(100) - 50, r.nextGaussian()};
            vectors[i] = r.doubles(W, -1e6, 1e6).toArray();
        }
        try (ParallelSums four = SumPool.of(4, 256); ParallelSums one = SumPool.of(1, 256)) {
            VarBook.Builder rows = builder();
            for (int i = 0; i < N; i++) {
                rows.trade(ids[i], vectors[i], W, texts[i], numbers[i]);
            }
            VarBook byRow = rows.build(one);
            VarBook.Builder columns = builder();
            for (double[] v : vectors) {
                columns.vector(v, W);
            }
            columns.attributes(ids, (c, k) -> texts[k][c], (c, k) -> numbers[k][c], four);
            VarBook byColumn = columns.build(four);
            assertThat(byColumn.tradeCount()).isEqualTo(N);
            for (Columns[] both : new Columns[][] {{byRow.trades(), byColumn.trades()}, {byRow.positions(), byColumn.positions()}}) {
                for (String c : both[0].textColumns()) {
                    assertThat(both[1].dictionary(c)).as(c).containsExactly(both[0].dictionary(c));
                    assertThat(both[1].codeColumn(c)).as(c).containsExactly(both[0].codeColumn(c));
                }
                for (String c : both[0].numberColumns()) {
                    assertThat(both[1].numberColumn(c)).as(c).containsExactly(both[0].numberColumn(c));
                }
            }
            List<Integer> order = new ArrayList<>();
            for (int i = 0; i < N; i++) {
                order.add(i);
            }
            order.sort(by(texts, "LEGAL_ENTITY").thenComparing(by(texts, "DESK")).thenComparing(by(texts, "TT_BOOK"))
                    .thenComparing(by(texts, "POSITION_ID")).thenComparing((Integer i) -> ids[i]));
            for (int o = 0; o < N; o++) {
                assertThat(byColumn.tradeId(o)).as("row " + o).isEqualTo(ids[order.get(o)]).isEqualTo(byRow.tradeId(o));
                assertThat(byColumn.tradeVector(o)).as("row " + o).containsExactly(vectors[order.get(o)]);
            }
            for (VarBook.Node n : byRow.nodes().values()) {
                assertThat(byColumn.aggregate(n.id())).as(n.id()).containsExactly(byRow.aggregate(n.id()));
            }
            assertThat(byColumn.nodes().keySet()).containsExactlyElementsOf(byRow.nodes().keySet());
        }
    }

    private static VarBook.Builder builder() {
        List<LocalDate> days = new ArrayList<>();
        for (int j = 0; j < W; j++) {
            days.add(LocalDate.of(2026, 1, 5).plusDays(j));
        }
        return new VarBook.Builder(LocalDate.of(2026, 1, 12), "HS-5", days, 1_024, Long.MAX_VALUE);
    }

    private static Comparator<Integer> by(String[][] texts, String column) {
        int c = VarBook.TRADE_TEXTS.indexOf(column);
        return Comparator.comparing(i -> texts[i][c] == null ? "" : texts[i][c]);
    }
}
