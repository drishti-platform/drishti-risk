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

import com.ash.drishtiplatform.api.engine.Control;
import com.ash.drishtiplatform.api.engine.Descriptor;
import com.ash.drishtiplatform.api.engine.EngineException;
import com.ash.drishtiplatform.api.engine.EngineException.Kind;
import com.ash.drishtiplatform.api.engine.Filter;
import com.ash.drishtiplatform.api.engine.Request;
import com.ash.drishtiplatform.api.engine.Table;
import com.ash.drishtiplatform.api.engine.Tables;
import com.ash.drishtiplatform.risk.kernel.vector.OrdinalSet;
import com.ash.drishtiplatform.risk.kernel.vector.ParallelSums;
import com.ash.drishtiplatform.quant.var.Backtest;
import com.ash.drishtiplatform.risk.market.calc.Columns;
import com.ash.drishtiplatform.risk.market.calc.VarBook;
import com.ash.drishtiplatform.quant.var.VarCalc;
import com.ash.drishtiplatform.quant.var.VarLens;
import com.ash.drishtiplatform.quant.var.VarMath;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * The computation contract's scope (ENGINE_INTEGRATION_DESIGN 18.1, EN-68): the host resolves every scope kind (a node, a system basket, a
 * scope expression, an ad-hoc or personal basket) to a row set and the engine never learns the kind. Two halves:
 *
 * <ul>
 *   <li><b>The index</b> ({@code scope-index}, {@code scope-positions}, {@code scope-position-values}, {@code scope-nodes},
 *       {@code scope-words}, {@code scope-limits}): what the engine derives from the rows and the host resolves over: each row's ordinal in
 *       the date's book (the canonical order of 18.4), its trade and position (the position rules are the engine's), the hierarchies'
 *       nodes as runs of ordinals, the positions' columns for rules, the hierarchy words and the system baskets' limits. Over the book of
 *       every row: a caller's visibility is applied to the row set, never by another book (EN-63).</li>
 *   <li><b>The measure</b> ({@code scope-var}): the VaR and ES of the rows the host names ({@code rows}, ordinals of the index), seen through
 *       the caller's visibility; a set that is a node whole ({@code node}) takes the node's stored aggregate, anything else the planner's
 *       sum, on the book converted to the reporting currency first: exactly how Drishti's in-tree route sums a scope, so the bits are its bits.</li>
 * </ul>
 *
 * <p><b>The lens</b> (i9a, V1/V2): {@code stressed}, {@code horizon}, {@code ten-day-method}, {@code lens-confidence} and
 * {@code lens-es-confidence} read every measure output through Drishti's {@link VarLens}, as its in-tree route reads a scope: the rows summed
 * on the lens's scenario set (the stress set's book when stressed: each row its trade's row there), then the lens applied to that 1-day
 * vector ({@code VarLens.apply}, {@code VarLens.measures}); a part's vector through the same lens, measured at the lens's confidences.
 * A request without a lens takes the paths it took before, to the bit.
 */
final class MarketScopes {

    static final Set<String> OUTPUTS = Set.of("scope-index", "scope-positions", "scope-position-values", "scope-nodes", "scope-words",
            "scope-limits", "scope-var", "scope-correlation", "scope-path", "scope-scenarios",
            "scope-contributions", "scope-backtest", "scope-pmatrix", "scope-pcomponents", "scope-pvar", "scope-matured-index", "scope-row-values");

    /** The node outputs a basket's own tree ({@code within-rows}) is answered for (node-var with matured items too). */
    static final Set<String> NODES = Set.of("node-var", "node-var-horizon", "node-pvar");

    /** True when {@code out} is a node output answered here: within-rows given, or node-var with matured items. */
    static boolean nodesOver(Request request, String out) {
        return NODES.contains(out) && (request.param("within-rows") instanceof Collection<?> c && !c.isEmpty()
                || out.equals("node-var") && matured(request));
    }

    /** True when the request asks the figures with matured items (Drishti's matured-items switch). */
    static boolean matured(Request request) {
        return Boolean.TRUE.equals(request.param("matured"));
    }

    /** The outputs a lens reads (the stress set's book when stressed). */
    static final Set<String> LENSED = Set.of("scope-var", "scope-path", "scope-backtest", "scope-contributions", "scope-pcomponents",
            "scope-pmatrix", "scope-pvar", "scope-scenarios");

    private final Descriptor descriptor;
    private final MarketOptions options;
    private final ParallelSums sums;
    private final MarketSession session;

    MarketScopes(Descriptor descriptor, MarketOptions options, ParallelSums sums, MarketSession session) {
        this.descriptor = descriptor;
        this.options = options;
        this.sums = sums;
        this.session = session;
    }

    /** One output; null when the book cannot be built (no FX for the reporting currency). */
    Table table(Request request, Control control, String out) throws EngineException {
        if (out.equals("scope-words")) {
            Tables.Builder t = Tables.of(descriptor.schema(out));
            options.words().forEach((w, h) -> t.row(w, h));
            return t.build();
        }
        if (out.equals("scope-limits")) {                               // in the reporting currency, as the nodes' limits (USD: as given)
            Object c = request.param("currency");
            String currency = c == null ? "USD" : String.valueOf(c);
            MarketBooks.Built usd = "USD".equalsIgnoreCase(currency) || currency.isBlank() ? null : session.allBook(request, control, "USD");
            Tables.Builder t = Tables.of(descriptor.schema(out));
            Map<String, OrdinalSet> whole = null;                       // a limited caller: a basket's limit only when they see every member row of it
            OrdinalSet sees = null;
            if (limited(request)) {
                MarketBooks.Built all = session.allBook(request, control, "USD");
                if (all == null) {
                    return null;
                }
                whole = MarketTables.basketMembers(all.book(), session.day(), options.words());
                sees = visible(request, all, control);
            }
            for (Map.Entry<String, Double> e : session.day().basketLimits.entrySet()) {
                if (whole != null && (whole.get(e.getKey()) == null || !sees.containsAll(whole.get(e.getKey())))) {
                    continue;                                           // a mixed basket or another desk's: no row, as for a basket without a limit
                }
                t.row(e.getKey(), usd == null ? e.getValue() : MarketBooks.limitIn(usd, currency, e.getValue()));
            }
            return t.build();
        }
        MarketBooks.Built usd = session.allBook(request, control, "USD");
        if (usd == null) {
            return null;
        }
        VarBook b = usd.book();
        if (out.equals("scope-matured-index")) {                        // a limited caller: the matured rows they see, at the whole matured book's ordinals
            MarketBooks.Built mb = session.maturedBook(request, control);
            return maturedIndex(mb.book(), limited(request) ? visible(request, mb, control) : OrdinalSet.range(0, mb.book().tradeCount()));
        }
        if (out.equals("scope-row-values")) {
            return rowValues(request, control, usd);
        }
        if (out.equals("scope-index") || out.equals("scope-positions") || out.equals("scope-position-values") || out.equals("scope-nodes")) {
            OrdinalSet sees = limited(request) ? visible(request, usd, control) : null;   // a limited caller: their rows only, ordinals of the whole book
            OrdinalSet singles = sees == null ? null : positions(request, usd, control);
            return switch (out) {
                case "scope-index" -> index(b, sees);
                case "scope-positions" -> positions(b, singles);
                case "scope-position-values" -> positionValues(inCurrency(request, control, usd, null).book(), singles);   // a rule's numbers in the reporting currency
                default -> nodes(b, sees);
            };
        }
        Over o = over(request, control, usd, !out.equals("scope-correlation"));
        if (o == null) {
            return null;                                                // the stress set has no book in USD (no FX): named as missing
        }
        return switch (out) {
            case "scope-correlation" -> scopeCorrelation(request, control, o);
            case "scope-path" -> scopePath(request, control, o);
            case "scope-scenarios" -> scenarios(o.usd, o.set != null ? o.set : session.day().set(String.valueOf(request.param("scenario-set"))));
            case "scope-contributions" -> scopeContributions(request, control, o);
            case "scope-backtest" -> scopeBacktest(request, control, o);
            case "scope-pmatrix" -> scopeMatrix(request, control, o);
            case "scope-pcomponents" -> scopeComponents(request, control, o);
            case "scope-pvar" -> scopePvar(request, control, o);
            default -> scopeVar(request, control, o);
        };
    }

    /**
     * Where a request's rows are summed and how they are read: the normal set's book of every row ({@code index}: what the rows name), the
     * lens's set's ({@code usd}: the stress set's when stressed, else the index itself), its set ({@code set}, null: the request's) and the
     * lens (null: no lens asked, the 1-day figures at the configured confidences).
     */
    private final class Over {
        final MarketBooks.Built index;
        final MarketBooks.Built usd;
        final MarketDay.ScenarioSet set;
        final VarLens lens;
        private java.util.Map<String, Integer> rowsThere;

        Over(MarketBooks.Built index, MarketBooks.Built usd, MarketDay.ScenarioSet set, VarLens lens) {
            this.index = index;
            this.usd = usd;
            this.set = set;
            this.lens = lens;
        }

        /** The index's rows as rows of the lens's book: themselves, or (the stress set) each trade's row there, a trade it lacks left out. */
        OrdinalSet there(OrdinalSet rows) {
            if (usd == index) {
                return rows;
            }
            if (rowsThere == null) {
                VarBook t = usd.book();
                rowsThere = new HashMap<>(Math.max(16, t.tradeCount() * 4 / 3 + 1));
                for (int o = 0; o < t.tradeCount(); o++) {
                    rowsThere.put(t.tradeId(o), o);
                }
            }
            VarBook ib = index.book();
            OrdinalSet.Builder out = new OrdinalSet.Builder();
            rows.forEach(o -> {
                Integer at = rowsThere.get(ib.tradeId(o));
                if (at != null) {
                    out.add(at);
                }
            });
            return out.build();
        }

        /** A row of the lens's book as the index's row (itself on the normal set; the stress set's trade's row of scope-index). */
        int indexRow(int there) {
            return usd == index ? there : index.book().tradeOrdinal(usd.book().tradeId(there));
        }

        /** The position of a row of the lens's book in the index's book (itself on the normal set; the trade's position in scope-index). */
        int indexPosition(int there) {
            return usd == index ? usd.book().positionOf(there) : index.book().positionOf(indexRow(there));
        }

        /** The configured calculator (a lens measures at its own confidences from it). */
        VarCalc base() {
            return options.calc();
        }

        /** The calculator the lens measures with (the configured one without a lens). */
        VarCalc calc() {
            return lens == null ? options.calc() : lens.calc(options.calc());
        }

        /** A vector through the lens (itself without one). */
        double[] apply(double[] oneDay) {
            return lens == null ? oneDay : lens.apply(oneDay);
        }
    }

    /** The request's {@link Over}; {@code lensed} false: the normal set, no lens (an output that takes none). Null: no book in USD. */
    private Over over(Request request, Control control, MarketBooks.Built usd, boolean lensed) throws EngineException {
        VarLens lens = lensed && MarketSession.lensed(request) ? new MarketHorizon(descriptor, options).lens(request) : null;
        if (lens == null || !lens.stressed()) {
            return new Over(usd, usd, null, lens);
        }
        MarketDay.ScenarioSet stress = session.day().stressSet();
        if (stress == null) {
            throw new EngineException("ENG-3005", Kind.REFUSED, "the date has no stress scenario set (SET_TYPE STRESS)");
        }
        MarketBooks.Built s = session.allBook(request, control, "USD", stress);
        return s == null ? null : new Over(usd, s, stress, lens);
    }

    /** The book of every row in the request's reporting currency (the same trades, positions and order as the USD book's), on {@code set}. */
    private MarketBooks.Built inCurrency(Request request, Control control, MarketBooks.Built usd, MarketDay.ScenarioSet set) throws EngineException {
        Object c = request.param("currency");
        String currency = c == null ? "" : String.valueOf(c);
        if (currency.isBlank() || "USD".equalsIgnoreCase(currency)) {
            return usd;
        }
        MarketBooks.Built b = set == null ? session.allBook(request, control, currency.toUpperCase(java.util.Locale.ROOT))
                : session.allBook(request, control, currency.toUpperCase(java.util.Locale.ROOT), set);
        if (b == null) {
            throw new EngineException("ENG-3005", Kind.REFUSED, "the date's scenario set has no FX for " + currency);
        }
        return b;
    }

    /** The rows of a book as a scope is resolved over them: the ordinal, the trade, its position, whether it was sent whole as a position. */
    private static Map<String, Object> indexColumns(VarBook b) {
        return indexColumns(b, OrdinalSet.range(0, b.tradeCount()));
    }

    /** The index columns of the rows {@code sees}, at the whole book's ordinals. */
    private static Map<String, Object> indexColumns(VarBook b, OrdinalSet sees) {
        int n = sees.size();
        long[] ordinal = new long[n];
        String[] trade = new String[n];
        long[] position = new long[n];
        boolean[] supplied = new boolean[n];
        int[] i = {0};
        sees.forEach(o -> {
            int k = i[0]++;
            ordinal[k] = o;
            trade[k] = b.tradeId(o);
            position[k] = b.positionOf(o);
            supplied[k] = b.supplied(o);
        });
        Map<String, Object> t = new HashMap<>();
        t.put("ORDINAL", ordinal);
        t.put("TRADE_ID", trade);
        t.put("POSITION", position);
        t.put("SUPPLIED", supplied);
        return t;
    }

    private Table index(VarBook b, OrdinalSet sees) {
        Columns tc = b.trades();
        int n = b.tradeCount();
        if (sees != null) {
            return indexOf(b, sees);
        }
        boolean[] cancelled = new boolean[n];
        String[] counterparty = new String[n];
        String[] entity = new String[n];
        for (int o = 0; o < n; o++) {
            cancelled[o] = b.cancelled(o);
            counterparty[o] = text(tc, "COUNTERPARTY", o);
            entity[o] = text(tc, "LEGAL_ENTITY", o);
        }
        Map<String, Object> t = indexColumns(b);
        t.put("CANCELLED", cancelled);
        t.put("COUNTERPARTY", counterparty);
        t.put("LEGAL_ENTITY", entity);
        return Tables.of(descriptor.schema("scope-index")).columns(t).build();
    }

    private Table positions(VarBook b, OrdinalSet singles) {
        if (singles != null) {
            return positionsOf(b, singles);
        }
        int n = b.positionCount();
        long[] position = new long[n];
        String[] id = new String[n];
        double[][] runs = new double[n][];
        for (int p = 0; p < n; p++) {
            double[][] of = {new double[0]};
            b.forEachPositionRun(p, (from, to) -> {
                double[] more = java.util.Arrays.copyOf(of[0], of[0].length + 2);
                more[more.length - 2] = from;
                more[more.length - 1] = to;
                of[0] = more;
            });
            position[p] = p;
            id[p] = b.positionId(p);
            runs[p] = of[0];
        }
        return Tables.of(descriptor.schema("scope-positions")).columns(Map.of("POSITION", position, "POSITION_ID", id, "RUNS", runs)).build();
    }

    /**
     * The positions' columns, long form (a rule names any of them): texts and numbers, nulls left out. About 20 rows a position, so the table
     * is made as whole columns, in its own order (position, then column name): nothing is boxed or sorted.
     */
    private Table positionValues(VarBook b, OrdinalSet singles) {
        Columns pc = b.positions();
        java.util.BitSet keep = kept(b, singles);
        if (pc == null) {
            return Tables.empty(descriptor.schema("scope-position-values"));
        }
        List<String> names = java.util.stream.Stream.concat(pc.textColumns().stream(), pc.numberColumns().stream()).sorted().toList();
        int w = names.size();
        int[][] codes = new int[w][];
        String[][] texts = new String[w][];
        double[][] numbers = new double[w][];
        long size = 0;
        for (int c = 0; c < w; c++) {
            codes[c] = pc.codeColumn(names.get(c));
            texts[c] = pc.dictionary(names.get(c));
            numbers[c] = pc.numberColumn(names.get(c));
            for (int p = 0; p < pc.rows(); p++) {
                if (keep != null && !keep.get(p)) {
                    continue;
                }
                size += codes[c] != null ? codes[c][p] < 0 ? 0 : 1 : Double.isNaN(numbers[c][p]) ? 0 : 1;
            }
        }
        int n = Math.toIntExact(size);
        long[] position = new long[n];
        String[] column = new String[n];
        String[] text = new String[n];
        double[] number = new double[n];
        int at = 0;
        for (int p = 0; p < pc.rows(); p++) {
            if (keep != null && !keep.get(p)) {
                continue;
            }
            for (int c = 0; c < w; c++) {
                boolean isText = codes[c] != null;
                if (isText ? codes[c][p] < 0 : Double.isNaN(numbers[c][p])) {
                    continue;
                }
                position[at] = p;
                column[at] = names.get(c);
                text[at] = isText ? texts[c][codes[c][p]] : null;
                number[at] = isText ? Double.NaN : numbers[c][p];
                if (Double.isInfinite(number[at])) {
                    throw new IllegalArgumentException("scope-position-values.NUMBER: " + names.get(c) + " of the position " + b.positionId(p) + " is "
                            + number[at] + " (NaN and infinities are not figures)");
                }
                at++;
            }
        }
        return Tables.of(descriptor.schema("scope-position-values")).columns(Map.of("POSITION", position, "COLUMN", column, "TEXT", text, "NUMBER", number))
                .build();
    }

    private Table nodes(VarBook b, OrdinalSet sees) {
        Tables.Builder t = Tables.of(descriptor.schema("scope-nodes"));
        for (VarBook.Node n : b.nodes().values()) {
            if (sees != null && !sees.intersects(n.members())) {
                continue;                                               // a node with none of the caller's rows: as one the date lacks
            }
            List<Integer> runs = new ArrayList<>();
            (sees == null ? n.members() : n.members().and(sees)).forEachRun((from, to) -> {
                runs.add(from);
                runs.add(to);
            });
            t.row(n.id(), n.hierarchy(), n.parent(), n.level(), n.name(), Double.isNaN(n.limit()) ? null : n.limit(), toDoubles(runs));
        }
        return t.build();
    }

    /**
     * The rows' VaR and ES. {@code rows}: ordinals of {@code scope-index}; the caller's visibility selects from them. {@code node}: the node
     * the rows are (its stored aggregate and per-currency totals are taken when the visible rows are its members whole). Through a lens:
     * the lens's vector and measures of that sum.
     */
    private Table scopeVar(Request request, Control control, Over o) throws EngineException {
        Summed a = summed(request, control, o, request.param("rows"), request.param("node"));
        if (a == null) {
            return null;                                                // the reporting currency has no FX on the set: named as missing
        }
        a = withMatured(request, control, o, a, request.param("node"));
        Lensed l = a.through(o);
        VarCalc.Measures ms = l.ms();
        Tables.Builder t = Tables.of(descriptor.schema("scope-var"));
        t.row((long) a.members(), (long) a.hidden(), ms.var(), ms.es(), ms.varScenario() < 0 ? null : (long) ms.varScenario(), l.v().clone());
        return t.build();
    }

    /**
     * The rows' P&amp;L path (EN-70: a path is the aggregate's vector, ranked): the summed scenario P&amp;L, the scenarios worst first in the
     * measures' own order (the order the VaR and ES are read from, so a ranked table and the VaR agree), the VaR rank and ES count, and a
     * histogram of {@code bins} equal bins. The VaR and ES are {@link #scopeVar}'s to the bit (the same sum and measures), through a lens
     * too; the 10-day sums name each window's first and last scenario (Drishti's {@code windowFrom} and the date a window is labelled with).
     */
    private Table scopePath(Request request, Control control, Over o) throws EngineException {
        Summed a = summed(request, control, o, request.param("rows"), request.param("node"));
        if (a == null) {
            return null;
        }
        a = withMatured(request, control, o, a, request.param("node"));
        Lensed l = a.through(o);
        VarCalc.Measures ms = l.ms();
        Object bp = request.param("bins");
        int bins = bp instanceof Number n ? n.intValue() : 40;
        if (bins < 1 || bins > 10_000) {
            throw new EngineException("ENG-3001", Kind.REFUSED, "bins is 1 to 10000, not " + bins);
        }
        VarCalc.Histogram h = VarCalc.histogram(l.v(), bins);
        double[] order = new double[ms.order().length];
        for (int i = 0; i < order.length; i++) {
            order[i] = ms.order()[i];
        }
        double[] counts = new double[h.counts().length];
        for (int i = 0; i < counts.length; i++) {
            counts[i] = h.counts()[i];
        }
        double[] from = null;
        double[] to = null;
        if (o.lens != null && o.lens.method() == VarLens.Method.SUM) {
            from = new double[l.v().length];
            to = new double[l.v().length];
            for (int i = 0; i < from.length; i++) {
                from[i] = i;
                to[i] = i + VarLens.TEN - 1;
            }
        }
        double[] worst = null;
        double[] worstPnl = null;
        double[] keys = null;
        if (!"parts".equals(partBy(request)) || request.param("parts") instanceof Collection<?>) {
            Listed ls = listed(request, control, o, a.set());
            if (ls == null) {
                return null;
            }
            boolean[] shown = shown(request, control, o, a.set(), ls);
            List<double[]> vs = new ArrayList<>();
            List<Integer> kept = new ArrayList<>();
            for (int i = 0; i < ls.parts().size(); i++) {
                if (shown[i]) {
                    vs.add(o.apply(ls.parts().get(i).v()));
                    kept.add(ls.key(i));
                }
            }
            if (!vs.isEmpty()) {                                        // Drishti's ranked table: the part that lost most (the first on a tie)
                int n = l.v().length;
                worst = new double[n];
                worstPnl = new double[n];
                for (int j = 0; j < n; j++) {
                    int w = 0;
                    for (int i = 1; i < vs.size(); i++) {
                        if (vs.get(i)[j] < vs.get(w)[j]) {
                            w = i;
                        }
                    }
                    worst[j] = w;
                    worstPnl[j] = vs.get(w)[j];
                }
                keys = ls.keyed() ? toDoubles(kept) : null;
            }
        }
        Tables.Builder t = Tables.of(descriptor.schema("scope-path"));
        t.row((long) a.members(), (long) a.hidden(), ms.var(), ms.es(), ms.varScenario() < 0 ? null : (long) ms.varScenario(), (long) ms.k(),
                (long) ms.esCount(), l.v().clone(), order, h.edges().clone(), counts, from, to, worst, worstPnl, keys);
        return t.build();
    }

    /**
     * The replayed history of a row set (Drishti's history of a scope without official records): the newest {@code days} scenario P&amp;Ls
     * of the set, summed as {@link #scopeVar} sums it, against the set's own VaR of the date, tested by {@link Backtest} (each day against
     * the VaR before it); in-sample, never a regulatory backtest. Through the 10-day horizon or the stress set, Drishti's in-tree replay:
     * the newest entries of the lens's vector against the lens's figures, nothing tested (backtesting is 1-day on the normal set); another
     * confidence on the 1-day normal set leaves the answer as it is (the Basel light is defined at the configured confidence).
     */
    private Table scopeBacktest(Request request, Control control, Over o) throws EngineException {
        Summed a = summed(request, control, o, request.param("rows"), request.param("node"));
        if (a == null) {
            return null;
        }
        Object dp = request.param("days");
        int days = dp instanceof Number d ? d.intValue() : 250;
        if (days < 2) {
            throw new EngineException("ENG-3001", Kind.REFUSED, "days is 2 or more, not " + days);
        }
        Tables.Builder t = Tables.of(descriptor.schema("scope-backtest"));
        if (o.lens != null && (o.lens.stressed() || o.lens.tenDay())) {
            Lensed l = a.through(o);
            double[] v = l.v();
            int n = Math.min(days, v.length);
            t.row((long) a.members(), (long) (v.length - n), l.ms().var(), l.ms().es(), 0L, null, null, null, null, null, null,
                    java.util.Arrays.copyOfRange(v, v.length - n, v.length), new double[n]);
            return t.build();
        }
        double[] v = a.v();
        VarCalc.Measures ms = options.calc().measures(v);
        int n = Math.min(days, v.length);
        double[] pnl = java.util.Arrays.copyOfRange(v, v.length - n, v.length);
        double[] var = new double[n];
        java.util.Arrays.fill(var, ms.var());
        Backtest bt = Backtest.of(pnl, var, options.calc().confidence());
        double[] flags = new double[n];
        for (int i = 0; i < n; i++) {
            flags[i] = bt.exceptionFlags()[i] ? 1 : 0;
        }
        t.row((long) a.members(), (long) (v.length - n), ms.var(), ms.es(), (long) bt.days(), (long) bt.exceptions(), bt.light(), bt.kupiecLr(),
                bt.kupiecPValue(), bt.christoffersenLr(), bt.christoffersenPValue(), pnl, flags);
        return t.build();
    }

    /**
     * The parts' parametric covariance and correlation matrix ({@code parts}: row sets ended by -1, in the host's order; {@code part-nodes}:
     * a part's node, for its stored aggregate when whole): each part summed as {@link #scopeVar} sums a row set (through the lens), the
     * matrix by {@code ParametricVar.matrix} (one {@code dgemm} through the bound linear algebra, named in {@code ENGINE}). One row per pair.
     */
    private Table scopeMatrix(Request request, Control control, Over o) throws EngineException {
        if (!(request.param("parts") instanceof Collection<?>)) {
            throw new EngineException("ENG-3001", Kind.REFUSED, "scope-pmatrix needs parts: row sets of scope-index, each ended by -1");
        }
        List<Summed> ps = hostParts(request, control, o);
        if (ps == null) {
            return null;
        }
        List<double[]> vectors = new ArrayList<>();
        ps.forEach(s -> vectors.add(o.apply(s.v())));
        com.ash.drishtiplatform.math.spi.ArrayBlas la = sums.gemm().la();   // the engine's bound linear algebra (OpenBLAS where bound, else Java)
        double[][][] cm = com.ash.drishtiplatform.quant.var.ParametricVar.matrix(vectors, options.parametric(), la);
        Tables.Builder t = Tables.of(descriptor.schema("scope-pmatrix"));
        for (int i = 0; i < vectors.size(); i++) {
            for (int j = 0; j < vectors.size(); j++) {
                t.row((long) i, (long) j, cm[0][i][j], cm[1][i][j], la.name());
            }
        }
        return t.build();
    }

    /** The parts the host named ({@code parts}: row sets of the index ended by -1; {@code part-nodes}: a part's node), each summed; null: no FX. */
    private List<Summed> hostParts(Request request, Control control, Over o) throws EngineException {
        if (!(request.param("parts") instanceof Collection<?> all)) {
            return null;
        }
        Object pn = request.param("part-nodes");
        String[] nodes = pn == null || String.valueOf(pn).isEmpty() ? new String[0] : String.valueOf(pn).split(",", -1);
        List<Summed> out = new ArrayList<>();
        List<Object> one = new ArrayList<>();
        for (Object x : all) {
            if (((Number) x).intValue() >= 0) {
                one.add(x);
                continue;
            }
            int i = out.size();
            OrdinalSet rows = rows(one, o.index.book().tradeCount()).and(visible(request, o.index, control));
            int pi = rows.isEmpty() ? -1 : o.index.book().positionOf(rows.first());
            if (!rows.isEmpty() && (rows.size() == 1 || pi >= 0 && o.index.book().positionMemberCountIn(pi, rows) == rows.size())) {
                singles(request, control, o.index, rows);               // a part that is one trade or one position
            }
            Summed s = part(request, control, o, one, i < nodes.length ? nodes[i] : null);
            if (s == null) {
                return null;
            }
            out.add(s);
            one = new ArrayList<>();
        }
        return out;
    }

    /**
     * Each part's figures in the rows' set ({@code parts}: row sets ended by -1; {@code part-nodes}: a part's node, for its stored aggregate
     * when whole; or {@code part-by position}: the set's positions, the engine's own, {@code top} the largest of them and a REST row): every
     * part summed as {@link #scopeVar} sums a row set, measured by the calculator's {@code contributions} against the set's own measures
     * (the same sum and measures as scope-var: its VaR and ES to the bit). Through a lens, Drishti's in-tree contributions: each part's
     * vector through the lens, the calculator at the lens's confidences, against the set's lens vector and measures. {@code scenario-day}:
     * each part's P&amp;L on that scenario of the lens's vector.
     */
    private Table scopeContributions(Request request, Control control, Over o) throws EngineException {
        Summed a = summed(request, control, o, request.param("rows"), request.param("node"));
        if (a == null) {
            return null;
        }
        String by = partBy(request);
        if (by.equals("parts") && !(request.param("parts") instanceof Collection<?>)) {
            throw new EngineException("ENG-3001", Kind.REFUSED, "scope-contributions needs parts: row sets of scope-index, each ended by -1 "
                    + "(or part-by position or trade)");
        }
        Listed ls = listed(request, control, o, a.set());
        if (ls == null) {
            return null;
        }
        List<Summed> ps = ls.parts();
        Lensed l = a.through(o);
        VarCalc calc = o.calc();
        List<VarCalc.Part> parts = new ArrayList<>(ps.size());
        List<double[]> vectors = new ArrayList<>(ps.size());
        for (int i = 0; i < ps.size(); i++) {
            double[] v = o.apply(ps.get(i).v());
            vectors.add(v);
            parts.add(new VarCalc.Part(Integer.toString(i), null, null, v, Double.NaN));
        }
        List<VarCalc.Contribution> cs = calc.contributions(l.v(), l.ms(), parts, i -> o.lens == null ? ps.get(i).own() : null);
        int scen = scenario(request, o, l.v().length);
        boolean[] shown = shown(request, control, o, a.set(), ls);
        boolean cut = false;
        for (boolean x : shown) {
            cut |= !x;
        }
        Tables.Builder t = Tables.of(descriptor.schema("scope-contributions"));
        for (int i = 0; i < cs.size(); i++) {
            if (!shown[i]) {
                continue;
            }
            VarCalc.Contribution c = cs.get(i);
            t.row((long) i, (long) ps.get(i).members(), c.standaloneVar(), c.standaloneEs(), c.componentVar(), c.componentEs(), c.pct(),
                    c.incrementalVar(), ls.positions() == null ? null : (long) ls.positions().get(i), scen < 0 ? null : vectors.get(i)[scen], null,
                    null, null, ls.trades() == null ? null : (long) ls.trades().get(i));
        }
        if (cut) {                                                      // the others as one part, and the totals over every part
            double[] rest = new double[l.v().length];
            int members = 0;
            int count = 0;
            double sumAlone = 0;
            for (int i = 0; i < cs.size(); i++) {
                sumAlone += cs.get(i).standaloneVar();
                if (!shown[i]) {
                    VarMath.addInto(rest, vectors.get(i));
                    members += ps.get(i).members();
                    count++;
                }
            }
            VarCalc.Contribution c = calc.contributions(l.v(), l.ms(), List.of(new VarCalc.Part("REST", null, null, rest, Double.NaN))).get(0);
            t.row(-1L, (long) members, c.standaloneVar(), c.standaloneEs(), c.componentVar(), c.componentEs(), c.pct(), c.incrementalVar(), null,
                    scen < 0 ? null : rest[scen], (long) count, sumAlone, VarMath.component(l.v(), l.ms().tail(), l.ms().scale()), null);
        }
        return t.build();
    }

    /** The request's {@code part-by}: {@code parts} (the host's row sets), {@code position} or {@code trade} (the engine's own). */
    private static String partBy(Request request) {
        Object p = request.param("part-by");
        return p == null ? "parts" : String.valueOf(p);
    }

    /**
     * The parts of a request, each summed as a row set: the host's ({@code parts}, {@code part-nodes}: {@code positions} and {@code trades}
     * null), or with {@code part-by} the row set's own positions ({@code positions} each part's position) or trades ({@code trades} each
     * part's row of scope-index, {@code positions} its position), in the book's order. The keys are the normal set's (scope-index's
     * rows and positions, what the host maps); {@code there} holds each part's position in the lens's book (the stress set's, whose
     * positions may differ when it lacks a trade), for sizing.
     */
    private record Listed(List<Summed> parts, List<Integer> positions, List<Integer> trades, List<Integer> there) {

        /** True when the engine listed the parts (each has a key the host maps). */
        boolean keyed() {
            return positions != null;
        }

        /** A part's key: its trade's row (part-by trade), its position (part-by position); its index for the host's parts. */
        int key(int i) {
            return trades != null ? trades.get(i) : positions != null ? positions.get(i) : i;
        }
    }

    /** The request's parts ({@link Listed}); null: no FX on the set. */
    private Listed listed(Request request, Control control, Over o, OrdinalSet set) throws EngineException {
        if (!partBy(request).equals("parts")) {                         // every position or trade of the scope, one by one
            singles(request, control, o.index, rows(request.param("rows"), o.index.book().tradeCount()).and(visible(request, o.index, control)));
        }
        switch (partBy(request)) {
            case "position" -> {
                List<Integer> positions = new ArrayList<>();
                List<Integer> there = new ArrayList<>();
                List<Summed> ps = positionParts(request, control, o, set, there, positions);
                return ps == null ? null : new Listed(ps, positions, null, there);
            }
            case "trade" -> {
                VarBook b = o.usd.book();
                List<Integer> rows = new ArrayList<>();
                set.forEach(rows::add);
                List<Summed> ps = new ArrayList<>(rows.size());
                List<Integer> positions = new ArrayList<>(rows.size());
                List<Integer> there = new ArrayList<>(rows.size());
                List<Integer> trades = new ArrayList<>(rows.size());
                for (int r : rows) {
                    control.check();
                    Summed s = summedThere(request, control, o, OrdinalSet.of(r), null, true, 0);
                    if (s == null) {
                        return null;
                    }
                    ps.add(s);
                    there.add(b.positionOf(r));
                    positions.add(o.indexPosition(r));
                    trades.add(o.indexRow(r));
                }
                return new Listed(ps, positions, trades, there);
            }
            default -> {
                List<Summed> ps = hostParts(request, control, o);
                return ps == null ? null : new Listed(ps, null, null, null);
            }
        }
    }

    /**
     * Which parts are rows: every one, or with {@code part-by} and {@code top} (more parts than it) the largest {@code top} by gross size as
     * Drishti's max-parts cut ranks them ({@link #largest}).
     */
    private boolean[] shown(Request request, Control control, Over o, OrdinalSet set, Listed ls) throws EngineException {
        int top = request.param("top") instanceof Number n ? n.intValue() : 0;
        boolean[] shown = new boolean[ls.parts().size()];
        if (!ls.keyed() || top <= 0 || shown.length <= top) {
            java.util.Arrays.fill(shown, true);
            return shown;
        }
        return largest(request, control, o, set, ls, top);
    }

    /**
     * The scenario {@code scenario-day} names in the lens's vector of {@code width} entries: an index, or a date (a 10-day window: its last
     * day, as Drishti labels a window); -1 when none is asked.
     */
    private static int scenario(Request request, Over o, int width) throws EngineException {
        Object p = request.param("scenario-day");
        String s = p == null ? "" : String.valueOf(p).strip();
        if (s.isEmpty()) {
            return -1;
        }
        if (s.chars().allMatch(Character::isDigit)) {
            int i = Integer.parseInt(s);
            if (i >= width) {
                throw new EngineException("ENG-3001", Kind.REFUSED, "scenario-day " + s + " is not a scenario of the window (0 to " + (width - 1) + ")");
            }
            return i;
        }
        List<LocalDate> all = o.usd.scenarios();
        List<LocalDate> dates = o.lens == null ? all : o.lens.dates(all);
        int i;
        try {
            i = dates.indexOf(LocalDate.parse(s));
        } catch (java.time.format.DateTimeParseException e) {
            i = -1;
        }
        if (i < 0) {
            throw new EngineException("ENG-3001", Kind.REFUSED, s + " is not a scenario date of " + o.usd.book().scenarioSet()
                    + (o.lens != null && o.lens.method() == VarLens.Method.SUM ? " that ends a 10-day window" : ""));
        }
        return i;
    }

    /**
     * The positions of a set of the lens's book (its rows there), in the book's order (the first row of each), each its rows in the set
     * summed as a part ({@link #part}): a position the set holds whole is its own row. {@code there} receives each part's position in the
     * lens's book, {@code positions} the same position of the normal set's book (scope-index's, what the host maps the key against).
     */
    private List<Summed> positionParts(Request request, Control control, Over o, OrdinalSet set, List<Integer> there, List<Integer> positions)
            throws EngineException {
        VarBook b = o.usd.book();
        java.util.BitSet seen = new java.util.BitSet();
        List<Integer> order = new ArrayList<>();
        List<Integer> firsts = new ArrayList<>();
        set.forEach(r -> {
            int pi = b.positionOf(r);
            if (pi >= 0 && !seen.get(pi)) {
                seen.set(pi);
                order.add(pi);
                firsts.add(r);
            }
        });
        List<Summed> out = new ArrayList<>(order.size());
        for (int x = 0; x < order.size(); x++) {
            int pi = order.get(x);
            control.check();
            OrdinalSet.Builder m = new OrdinalSet.Builder();
            b.forEachPositionMemberIn(pi, set, m::add);
            Summed s = summedThere(request, control, o, m.build(), null, true, 0);
            if (s == null) {
                return null;
            }
            out.add(s);
            there.add(pi);
            positions.add(o.indexPosition(firsts.get(x)));
        }
        return out;
    }

    /**
     * Which of the parts are rows when they are more than {@code top}: the largest by gross size as Drishti's max-parts cut ranks them
     * ({@code VarViews.Sizer} and {@code largest}: a position's MARKET_VALUE when the set holds it whole, else its rows' absolute PV, else
     * their absolute QUANTITY; a trade's absolute PV, else its absolute QUANTITY; ties the first), on the book in the reporting currency.
     */
    private boolean[] largest(Request request, Control control, Over o, OrdinalSet set, Listed ls, int top) throws EngineException {
        VarBook b = inCurrency(request, control, o.usd, o.set).book();
        double[] mv = b.positions() == null ? null : b.positions().numberColumn("MARKET_VALUE");
        double[] pv = b.trades() == null ? null : b.trades().numberColumn("PV");
        double[] qty = b.trades() == null ? null : b.trades().numberColumn("QUANTITY");
        java.util.function.IntToDoubleFunction trade = r -> {
            double p = pv == null ? Double.NaN : pv[r];
            double q = qty == null ? Double.NaN : qty[r];
            return Double.isNaN(p) ? Math.abs(Double.isNaN(q) ? 0 : q) : Math.abs(p);
        };
        int n = ls.parts().size();
        double[] size = new double[n];
        for (int i = 0; i < n; i++) {
            if (ls.trades() != null) {
                size[i] = trade.applyAsDouble(ls.parts().get(i).set().first());   // the trade's row of the lens's book
                continue;
            }
            int pi = ls.there().get(i);
            double m = mv == null ? Double.NaN : mv[pi];
            if (!Double.isNaN(m) && b.positionWithin(pi, set)) {
                size[i] = Math.abs(m);
                continue;
            }
            double[] s = {0};
            b.forEachPositionMemberIn(pi, set, r -> s[0] += trade.applyAsDouble(r));
            size[i] = s[0];
        }
        Integer[] idx = new Integer[n];
        for (int i = 0; i < n; i++) {
            idx[i] = i;
        }
        java.util.Arrays.sort(idx, (x, y) -> {
            int k = Double.compare(size[y], size[x]);
            return k != 0 ? k : Integer.compare(x, y);
        });
        boolean[] keep = new boolean[n];
        for (int i = 0; i < top; i++) {
            keep[idx[i]] = true;
        }
        return keep;
    }

    /**
     * Each part's parametric component in the rows' set ({@code parts}: row sets ended by -1; {@code part-nodes}: a part's node, for its
     * stored aggregate when whole): every part summed as {@link #scopeVar} sums a row set, measured by {@code ParametricVar.component}
     * against the set's own normal fit (as node-pvar-components measures a node's children; Drishti's parametric columns of a scope's
     * positions). Within relative 1e-12, as node-pvar. Through a lens: the set's fit is {@link #scopePvar}'s and each part's vector is read
     * through the lens (Drishti's in-tree parametric columns of a lensed scope).
     */
    private Table scopeComponents(Request request, Control control, Over o) throws EngineException {
        Summed a = summed(request, control, o, request.param("rows"), request.param("node"));
        if (a == null) {
            return null;
        }
        if (!(request.param("parts") instanceof Collection<?>)) {
            throw new EngineException("ENG-3001", Kind.REFUSED, "scope-pcomponents needs parts: row sets of scope-index, each ended by -1");
        }
        Lensed l = a.through(o);
        com.ash.drishtiplatform.quant.var.ParametricVar.Figures f = o.lens == null ? com.ash.drishtiplatform.quant.var.ParametricVar.of(a.v(),
                options.calc().confidence(), options.calc().esConfidence(), options.parametric()) : MarketParametric.figures(l.v(), a.v(), o.lens, options);
        List<Summed> ps = hostParts(request, control, o);
        if (ps == null) {
            return null;
        }
        Tables.Builder t = Tables.of(descriptor.schema("scope-pcomponents"));
        for (int i = 0; i < ps.size(); i++) {
            com.ash.drishtiplatform.quant.var.ParametricVar.Component k = com.ash.drishtiplatform.quant.var.ParametricVar.component(o.apply(ps.get(i).v()), l.v(), f);
            t.row((long) i, k.rho(), k.componentVar(), k.componentEs(), k.standaloneVar(), k.incrementalVar(), k.sigma(), k.mu(), k.cov());
        }
        return t.build();
    }

    /**
     * The normal fit of a row set (i9a, V8), as node-pvar fits a node: summed as {@link #scopeVar} sums it, the figures of
     * {@code ParametricVar.of} at the configured confidences, or through a lens {@link MarketParametric#figures} (the lens's vector, or the
     * 1-day fit scaled under square-root-of-time); HVAR and K the historical figures of the same vector, the lens's through a lens.
     */
    private Table scopePvar(Request request, Control control, Over o) throws EngineException {
        Summed a = summed(request, control, o, request.param("rows"), request.param("node"));
        if (a == null) {
            return null;
        }
        Lensed l = a.through(o);
        com.ash.drishtiplatform.quant.var.ParametricVar.Figures f = o.lens == null ? com.ash.drishtiplatform.quant.var.ParametricVar.of(a.v(),
                options.calc().confidence(), options.calc().esConfidence(), options.parametric()) : MarketParametric.figures(l.v(), a.v(), o.lens, options);
        VarCalc.Measures h = l.ms();
        VarBook b = o.usd.book();
        String set = b.scenarioSet().replaceFirst("/\\d+$", "");         // the set's id: a book cut to a window is labelled id/window
        String last = b.scenarioDates().isEmpty() ? null : b.scenarioDates().get(b.scenarioDates().size() - 1).toString();
        Tables.Builder t = Tables.of(descriptor.schema("scope-pvar"));
        t.row((long) a.members(), (long) a.hidden(), (long) l.v().length, f.fit().mu(), f.fit().sigma(), f.z(), f.var(), f.es(), h.var(),
                (long) f.beyond(), f.expectedBeyond(), f.fit().skew(), f.fit().excessKurtosis(), f.zEs(), f.esFactor(), (long) h.k(), set, last);
        return t.build();
    }

    /** A row set's summed P&amp;L in the reporting currency as scope-var sums it, on the normal set (the what-if's before on any scope the host resolved). */
    double[] rowsVector(Request request, Control control) throws EngineException {
        MarketBooks.Built usd = session.allBook(request, control, "USD");
        if (usd == null) {
            throw new EngineException("ENG-3005", Kind.REFUSED, "the date's scenario set has no book in USD");
        }
        Summed a = summed(request, control, new Over(usd, usd, null, null), request.param("rows"), request.param("node"));
        return a == null ? null : a.v();
    }

    /**
     * The window's scenario dates, oldest first: what a scope's PNL index means; each row names the set they are of ({@code set}: the stress
     * set through the stressed lens, else the request's), its description and synthetic flag, as Drishti's lens.stressSet says them.
     */
    private Table scenarios(MarketBooks.Built usd, MarketDay.ScenarioSet set) {
        String id = set != null ? set.id() : usd.book().scenarioSet().replaceFirst("/\\d+$", "");   // a book cut to a window is labelled id/window
        String about = set == null ? null : set.description();
        boolean synthetic = set != null && set.synthetic();
        Tables.Builder t = Tables.of(descriptor.schema("scope-scenarios"));
        for (int j = 0; j < usd.scenarios().size(); j++) {
            t.row((long) j, usd.scenarios().get(j).toString(), id, about, synthetic);
        }
        return t.build();
    }

    /**
     * Correlation and beta (EN-70: a measure is a function of aggregates): of the rows' summed P&amp;L against another row set's
     * ({@code against}: a desk against the firm, a position against an index's rows), over the same scenarios, in the same currency.
     * Pearson correlation; beta the covariance over the other's variance; each sum in scenario order, so the bits are fixed by the inputs.
     */
    private Table scopeCorrelation(Request request, Control control, Over o) throws EngineException {
        Summed a = summed(request, control, o, request.param("rows"), request.param("node"));
        Summed b = summed(request, control, o, request.param("against"), null);
        if (a == null || b == null) {
            return null;
        }
        double[] x = a.v();
        double[] y = b.v();
        int n = Math.min(x.length, y.length);
        double mx = 0;
        double my = 0;
        for (int j = 0; j < n; j++) {
            mx += x[j];
            my += y[j];
        }
        mx /= n;
        my /= n;
        double sxx = 0;
        double syy = 0;
        double sxy = 0;
        for (int j = 0; j < n; j++) {
            double dx = x[j] - mx;
            double dy = y[j] - my;
            sxx += dx * dx;
            syy += dy * dy;
            sxy += dx * dy;
        }
        Double corr = sxx == 0 || syy == 0 ? null : sxy / Math.sqrt(sxx * syy);
        Double beta = syy == 0 ? null : sxy / syy;
        Tables.Builder t = Tables.of(descriptor.schema("scope-correlation"));
        t.row((long) a.members(), (long) b.members(), (long) n, corr, beta, n < 2 ? null : Math.sqrt(sxx / (n - 1)), n < 2 ? null : Math.sqrt(syy / (n - 1)));
        return t.build();
    }

    // ------------------------------------------------------------------------------------------- matured items, a basket's own tree (i9a, V3 V4 V5)

    /**
     * {@code a} with its scope's matured records added (Drishti's {@code VarService.withMatured}), or {@code a} itself when the request does
     * not ask them or the scope has none: the same scope on the matured records' book ({@code matured-rows}, ordinals of scope-matured-index;
     * else the node's members there, {@code node}), the caller's visibility selecting; their vector (the book's planner sum, in USD, or in the
     * reporting currency by {@code CurrencyTotals} as in-tree) added to the scope's 1-day vector, scenario by scenario; the measures then
     * taken of that sum (through the lens after). Refused, in Drishti's words, on the stress set, when the matured records are more than 1% of
     * the date's (over 100: VarMaturedItems keeps none), and when the reporting currency lacks a rate of theirs.
     */
    private Summed withMatured(Request request, Control control, Over o, Summed a, Object nodeParam) throws EngineException {
        if (!matured(request)) {
            return a;
        }
        if (o.lens != null && o.lens.stressed()) {
            throw new EngineException("ENG-3001", Kind.REFUSED, "stressed VaR revalues today's positions: matured items are not added to it");
        }
        MarketBooks.Built m = session.maturedBook(request, control);
        VarBook mb = m.book();
        int booked = o.index.book().tradeCount();
        if (mb.tradeCount() > 100 && mb.tradeCount() > 0.01 * (booked + mb.tradeCount())) {
            throw new EngineException("ENG-3001", Kind.REFUSED, mb.tradeCount() + " matured records are more than 1% of the date's records: "
                    + "not kept, so the switch cannot add them on this date");
        }
        if (mb.tradeCount() == 0) {
            return a;                                                   // none on the date: the figure is the official one
        }
        String node = nodeParam == null ? "" : String.valueOf(nodeParam);
        Object mr = request.param("matured-rows");
        OrdinalSet set;
        if (mr instanceof Collection<?>) {
            set = rows(mr, mb.tradeCount());
            if (!node.isBlank()) {
                VarBook.Node n = mb.node(node);
                set = n == null ? OrdinalSet.range(0, 0) : set.and(n.members());
            }
        } else if (!node.isBlank()) {
            VarBook.Node n = mb.node(node);
            set = n == null ? OrdinalSet.range(0, 0) : n.members();
        } else {
            throw new EngineException("ENG-3001", Kind.REFUSED, "matured items of a row set that is not a node need matured-rows: the ordinals "
                    + "of scope-matured-index the scope resolves to");
        }
        set = set.and(visible(request, m, control));
        if (set.isEmpty()) {
            return a;                                                   // the scope names nothing matured
        }
        String currency = String.valueOf(request.param("currency")).toUpperCase(java.util.Locale.ROOT);
        double[] add;
        if ("USD".equals(currency) || currency.isBlank() || "NULL".equals(currency)) {
            add = mb.vector(set, sums);
        } else {
            add = com.ash.drishtiplatform.risk.market.calc.CurrencyTotals.of(mb, set, m.fx(), sums).in(m.fx(), currency);
            if (add == null) {
                throw new EngineException("ENG-3001", Kind.REFUSED, "the date's FX lacks a currency of its matured items: they are added in USD only");
            }
        }
        double[] one = a.v().clone();
        for (int j = 0; j < one.length && j < add.length; j++) {
            one[j] += add[j];
        }
        return new Summed(one, a.members(), a.hidden(), null, a.set());
    }

    /** The matured records' own index (scope-matured-index): what matured-rows names. */
    private Table maturedIndex(VarBook mb, OrdinalSet sees) {
        return Tables.of(descriptor.schema("scope-matured-index")).columns(indexColumns(mb, sees)).build();
    }

    /**
     * The trade columns the parts of a scope are grouped by (Drishti's {@code by=desk}, {@code book}, {@code attribute:<COLUMN>} over a
     * column of the VaR book's trades): each visible row's value of each column asked, long form, a null value left out.
     */
    private Table rowValues(Request request, Control control, MarketBooks.Built usd) throws EngineException {
        VarBook b = usd.book();
        Columns tc = b.trades();
        Object cp = request.param("columns");
        List<String> cols = new ArrayList<>();
        for (String c : (cp == null ? "" : String.valueOf(cp)).split(",")) {
            String x = c.strip().toUpperCase(java.util.Locale.ROOT);
            if (!x.isEmpty() && !cols.contains(x)) {
                cols.add(x);
            }
        }
        if (cols.isEmpty()) {
            throw new EngineException("ENG-3001", Kind.REFUSED, "scope-row-values needs columns: the trade columns to list, comma-separated");
        }
        List<String> have = tc == null ? List.of() : tc.textColumns();
        for (String c : cols) {
            if (!have.contains(c)) {
                throw new EngineException("ENG-3001", Kind.REFUSED, c + " is not a column of the book's trades (" + String.join(", ", have)
                        + "): a trade valuation's column is the host's to join by TRADE_ID");
            }
        }
        OrdinalSet rows = request.param("rows") instanceof Collection<?> ? rows(request.param("rows"), b.tradeCount())
                : OrdinalSet.range(0, b.tradeCount());
        rows = rows.and(visible(request, usd, control));
        Tables.Builder t = Tables.of(descriptor.schema("scope-row-values"));
        rows.forEach(o -> {
            for (String c : cols) {
                String v = tc.text(c, o);
                if (v != null) {
                    t.row((long) o, c, v);
                }
            }
        });
        return t.build();
    }

    /**
     * node-var, node-var-horizon or node-pvar of a basket's own tree (Drishti's {@code VarViews.tree} within: each node's figures those of
     * {@code (within) & NODE:id}, a node none of the rows are in left out, no limits) or, node-var with {@code matured}, every node with its
     * matured records added ({@code VarViews.walk} with the switch: limit use stays on the official VaR). Each node's part summed as
     * scope-var sums a row set (the node whole: its stored aggregate), through the request's lens as node-var-horizon and node-pvar read one.
     */
    Table nodes(Request request, Control control, String out) throws EngineException {
        return nodes(request, control, out, null);
    }

    /** {@link #nodes(Request, Control, String)}, each node's measured vector put in {@code vectors} (by NODE_ID) when given: the explain contract. */
    Table nodes(Request request, Control control, String out, Map<String, double[]> vectors) throws EngineException {
        MarketBooks.Built usd = session.allBook(request, control, "USD");
        if (usd == null) {
            return null;
        }
        Over o = over(request, control, usd, !out.equals("node-var"));
        if (o == null) {
            return null;
        }
        VarBook ib = o.index.book();
        Object wr = request.param("within-rows");
        boolean basket = wr instanceof Collection<?> c && !c.isEmpty();
        OrdinalSet within = basket ? rows(wr, ib.tradeCount()) : OrdinalSet.range(0, ib.tradeCount());
        OrdinalSet sees = visible(request, o.index, control);
        boolean matured = out.equals("node-var") && matured(request);
        VarLens horizon = out.equals("node-var-horizon") ? new MarketHorizon(descriptor, options).lens(request) : null;
        String setId = out.equals("node-var-horizon") ? session.setOf(request) : null;
        Tables.Builder t = Tables.of(descriptor.schema(out));
        for (VarBook.Node n : ib.nodes().values()) {
            control.check();
            OrdinalSet asked = within.and(n.members());
            OrdinalSet set = asked.and(sees);
            if (set.isEmpty()) {
                continue;                                               // none of the rows (or none the caller sees) in the node: left out
            }
            Summed a = summedThere(request, control, o, o.there(set), n.id(), false, asked.size() - set.size());
            if (a == null) {
                return null;
            }
            switch (out) {
                case "node-var" -> {
                    VarCalc.Measures official = a.measures(o.calc());
                    Summed w = matured ? withMatured(request, control, o, a, n.id()) : a;
                    VarCalc.Measures ms = w == a ? official : w.measures(o.calc());
                    if (vectors != null) {
                        vectors.put(n.id(), w.v());
                    }
                    // the node's limit in the reporting currency, as a converted book holds it; none in a basket's own tree
                    Double limit = basket || Double.isNaN(n.limit()) ? null : MarketBooks.limitIn(o.index, String.valueOf(request.param("currency")), n.limit());
                    Double use = limit == null || limit == 0 ? null : official.var() / limit;
                    t.row(n.id(), n.hierarchy(), n.parent(), n.level(), n.name(), (long) a.members(), ms.var(), ms.es(), Math.round(ms.var()),
                            Math.round(ms.es()), ms.varScenario() < 0 ? null : (long) ms.varScenario(), limit, use);
                }
                case "node-var-horizon" -> {
                    double[] one = a.v();
                    double[] lensed = horizon.apply(one);
                    VarCalc.Measures ms = horizon.measures(options.calc(), one, lensed);
                    if (vectors != null) {
                        vectors.put(n.id(), lensed);
                    }
                    t.row(n.id(), n.hierarchy(), setId, horizon.horizon(), horizon.methodName(), (long) horizon.width(one.length), ms.var(), ms.es());
                }
                default -> {
                    Lensed l = a.through(o);
                    com.ash.drishtiplatform.quant.var.ParametricVar.Figures f = o.lens == null ? com.ash.drishtiplatform.quant.var.ParametricVar.of(a.v(),
                            options.calc().confidence(), options.calc().esConfidence(), options.parametric())
                            : MarketParametric.figures(l.v(), a.v(), o.lens, options);
                    VarCalc.Measures h = l.ms();
                    if (vectors != null) {
                        vectors.put(n.id(), l.v());
                    }
                    VarBook b = o.usd.book();
                    String label = b.scenarioSet().replaceFirst("/\\d+$", "");
                    String last = b.scenarioDates().isEmpty() ? null : b.scenarioDates().get(b.scenarioDates().size() - 1).toString();
                    t.row(n.id(), n.hierarchy(), (long) l.v().length, f.fit().mu(), f.fit().sigma(), f.z(), f.var(), f.es(), h.var(),
                            (long) f.beyond(), f.expectedBeyond(), f.fit().skew(), f.fit().excessKurtosis(), f.zEs(), f.esFactor(), (long) h.k(), label, last);
                }
            }
        }
        return t.build();
    }

    /** A sum through the lens: its vector ({@code v}, the 1-day one itself without a lens) and measures. */
    private record Lensed(double[] v, VarCalc.Measures ms) {}

    /**
     * A row set's summed 1-day scenario P&amp;L as the caller sees it, with its counts, its rows in the lens's book ({@code set}), and its
     * measures when the session keeps them (a node whole: the node's); null when the currency has no FX.
     */
    private record Summed(double[] v, int members, int hidden, VarCalc.Measures own, OrdinalSet set) {

        /** The measures of the sum: the kept ones, else measured now (the same calculator on the same vector: the same bits). */
        VarCalc.Measures measures(VarCalc calc) {
            return own != null ? own : calc.measures(v);
        }

        /** Through the request's lens ({@code VarLens.apply} and {@code VarLens.measures}); without one the 1-day vector and measures. */
        Lensed through(Over o) {
            if (o.lens == null) {
                return new Lensed(v, measures(o.calc()));
            }
            double[] lv = o.lens.apply(v);
            return new Lensed(lv, o.lens.measures(o.base(), v, lv));
        }
    }

    private Summed summed(Request request, Control control, Over o, Object rowsParam, Object nodeParam) throws EngineException {
        return sum(request, control, o, rowsParam, nodeParam, false);
    }

    /**
     * One part of a scope (a child node, a position, a trade) summed as Drishti's in-tree parts are: a node whole is its aggregate, a
     * position whole its own row ({@link VarBook#positionVector}), anything else the planner's sum of its rows.
     */
    private Summed part(Request request, Control control, Over o, Object rowsParam, Object nodeParam) throws EngineException {
        return sum(request, control, o, rowsParam, nodeParam, true);
    }

    private Summed sum(Request request, Control control, Over o, Object rowsParam, Object nodeParam, boolean part) throws EngineException {
        VarBook b = o.index.book();
        OrdinalSet asked = rows(rowsParam, b.tradeCount());
        OrdinalSet set = asked.and(visible(request, o.index, control));
        // a limited caller is never told how many rows are outside their view (8.6 rule 8): the count would move with another desk's rows
        return summedThere(request, control, o, o.there(set), nodeParam, part, limited(request) ? 0 : asked.size() - set.size());
    }

    /** The rows {@code set} of the lens's book (already selected by the caller's visibility) summed; {@code hidden} the rows left out. */
    private Summed summedThere(Request request, Control control, Over o, OrdinalSet set, Object nodeParam, boolean part, int hidden)
            throws EngineException {
        MarketBooks.Built usd = o.usd;
        VarBook b = usd.book();
        String node = nodeParam == null ? "" : String.valueOf(nodeParam);
        VarBook.Node n = node.isBlank() ? null : b.node(node);
        boolean whole = n != null && set.equals(n.members());
        String currency = String.valueOf(request.param("currency")).toUpperCase(java.util.Locale.ROOT);
        control.check();
        // the book converted to the reporting currency first, then summed (Drishti owner decision 2026-11-27: one rule in every currency;
        // node-var reads the same converted book, so a node whole is its figure to the bit)
        MarketBooks.Built cbuilt = "USD".equals(currency) || currency.isBlank() ? usd : inCurrency(request, control, usd, o.set);
        VarBook cb = cbuilt.book();
        if (whole) {
            return new Summed(cb.aggregate(n.id()), set.size(), hidden, cbuilt.derived().node(n.id()), set);
        }
        int pi = part && !set.isEmpty() ? cb.positionOf(set.first()) : -1;
        if (pi >= 0 && cb.positionMemberCount(pi) == set.size() && cb.positionWithin(pi, set)) {
            return new Summed(cb.positionVector(pi), set.size(), hidden, cbuilt.derived().position(pi), set);
        }
        return new Summed(cb.vector(set, sums), set.size(), hidden, null, set);
    }

    /**
     * The book's rows the request's visibility lets the caller read (the in-tree view's {@code visible()}), made once per book and
     * visibility signature and kept with the book (session state): a caller who sees every row reads every row.
     */
    OrdinalSet visible(Request request, MarketBooks.Built built, Control control) throws EngineException {
        Filter[] see = MarketSession.visibility(request);
        VarBook b = built.book();
        com.ash.drishtiplatform.api.engine.Visibility.Grants g = MarketGrants.of(request);
        if (see[0] == Filter.ALL && see[1] == Filter.ALL && g.all()) {
            return OrdinalSet.range(0, b.tradeCount());                 // the fast path: no set is built
        }
        OrdinalSet have = built.derived().visible(request.visibility().signature());
        if (have == null) {
            OrdinalSet rows = see[0] == Filter.ALL && see[1] == Filter.ALL ? OrdinalSet.range(0, b.tradeCount()) : selected(see, b, control);
            have = built.derived().keepVisible(request.visibility().signature(), g.all() ? rows : rows.and(MarketGrants.members(g, b, false)));
        }
        return have;
    }

    /** The visible rows the caller may also see one by one: of the nodes granted at positions level (every visible row for every node). */
    OrdinalSet positions(Request request, MarketBooks.Built built, Control control) throws EngineException {
        com.ash.drishtiplatform.api.engine.Visibility.Grants g = MarketGrants.of(request);
        OrdinalSet sees = visible(request, built, control);
        if (g.all()) {
            return sees;
        }
        String key = request.visibility().signature() + "\u0000positions";
        OrdinalSet have = built.derived().visible(key);
        return have != null ? have : built.derived().keepVisible(key, sees.and(MarketGrants.members(g, built.book(), true)));
    }

    /** True when the caller does not see every row: a row rule or node grants (no count of the others, the index cut to theirs). */
    static boolean limited(Request request) throws EngineException {
        Filter[] see = MarketSession.visibility(request);
        return see[0] != Filter.ALL || see[1] != Filter.ALL || MarketGrants.limited(request);
    }

    /** Refuses parts that show single positions or trades the caller may not see one by one ({@code rows}: ordinals of the index). */
    private void singles(Request request, Control control, MarketBooks.Built index, OrdinalSet rows) throws EngineException {
        if (MarketGrants.limited(request) && !positions(request, index, control).containsAll(rows)) {
            throw new EngineException("ENG-4003", Kind.NOT_PERMITTED, MarketGrants.NO_SINGLES);
        }
    }

    /** scope-index of {@code sees} only. */
    private Table indexOf(VarBook b, OrdinalSet sees) {
        Columns tc = b.trades();
        int n = sees.size();
        long[] ordinal = new long[n];
        String[] trade = new String[n];
        long[] position = new long[n];
        boolean[] supplied = new boolean[n];
        boolean[] cancelled = new boolean[n];
        String[] counterparty = new String[n];
        String[] entity = new String[n];
        int[] i = {0};
        sees.forEach(o -> {
            int k = i[0]++;
            ordinal[k] = o;
            trade[k] = b.tradeId(o);
            position[k] = b.positionOf(o);
            supplied[k] = b.supplied(o);
            cancelled[k] = b.cancelled(o);
            counterparty[k] = text(tc, "COUNTERPARTY", o);
            entity[k] = text(tc, "LEGAL_ENTITY", o);
        });
        Map<String, Object> t = new HashMap<>();
        t.put("ORDINAL", ordinal);
        t.put("TRADE_ID", trade);
        t.put("POSITION", position);
        t.put("SUPPLIED", supplied);
        t.put("CANCELLED", cancelled);
        t.put("COUNTERPARTY", counterparty);
        t.put("LEGAL_ENTITY", entity);
        return Tables.of(descriptor.schema("scope-index")).columns(t).build();
    }

    /** The positions with a row in {@code singles}, each position's runs cut to them. */
    private Table positionsOf(VarBook b, OrdinalSet singles) {
        List<Long> position = new ArrayList<>();
        List<String> id = new ArrayList<>();
        List<double[]> runs = new ArrayList<>();
        for (int p = 0; p < b.positionCount(); p++) {
            OrdinalSet.Builder rows = new OrdinalSet.Builder();
            b.forEachPositionRun(p, (from, to) -> {
                for (int o = from; o < to; o++) {
                    if (singles.contains(o)) {
                        rows.add(o);
                    }
                }
            });
            OrdinalSet mine = rows.build();
            if (mine.isEmpty()) {
                continue;
            }
            List<Integer> r = new ArrayList<>();
            mine.forEachRun((from, to) -> {
                r.add(from);
                r.add(to);
            });
            position.add((long) p);
            id.add(b.positionId(p));
            runs.add(toDoubles(r));
        }
        return Tables.of(descriptor.schema("scope-positions")).columns(Map.of("POSITION", position.stream().mapToLong(Long::longValue).toArray(),
                "POSITION_ID", id.toArray(new String[0]), "RUNS", runs.toArray(new double[0][]))).build();
    }

    /** The positions with a row in {@code singles}; null keeps every position. */
    private static java.util.BitSet kept(VarBook b, OrdinalSet singles) {
        if (singles == null) {
            return null;
        }
        java.util.BitSet keep = new java.util.BitSet();
        for (int p = 0; p < b.positionCount(); p++) {
            boolean[] any = {false};
            b.forEachPositionRun(p, (from, to) -> any[0] |= singles.countIn(from, to) > 0);
            keep.set(p, any[0]);
        }
        return keep;
    }

    /**
     * The rows of the book a visibility passes: each vector input's key, trade and position and the filter's columns read in one pass
     * (no vector), each row tested under its own input's filter; a trade delivered in both inputs is tested as its scenario-PV row.
     */
    private OrdinalSet selected(Filter[] see, VarBook b, Control control) throws EngineException {
        Map<String, Boolean> passes = new HashMap<>();
        MarketDay day = session.day();
        MarketDay.Vectors[] inputs = {MarketDay.PV_INPUT, MarketDay.PNL_INPUT};
        for (int k = 0; k < inputs.length; k++) {
            com.ash.drishtiplatform.api.engine.InputTable t = day.vectors(inputs[k]);
            if (t == null) {
                continue;
            }
            Filter f = see[k];
            java.util.Set<String> cols = new java.util.TreeSet<>(f.columns());
            cols.add("TRADE_ID");
            cols.add("POSITION_ID");
            MarketRows rows = MarketRows.read(t, inputs[k].key(), cols, control);
            for (int r = 0; r < rows.size(); r++) {
                int row = r;
                String trade = rows.text("TRADE_ID", row);
                String id = trade != null ? trade : rows.text("POSITION_ID", row);
                if (id != null && !passes.containsKey(id)) {
                    passes.put(id, f == Filter.ALL || f.test(c -> rows.text(c, row)));
                }
            }
        }
        OrdinalSet.Builder out = new OrdinalSet.Builder();
        for (int o = 0; o < b.tradeCount(); o++) {
            if (Boolean.TRUE.equals(passes.get(b.tradeId(o)))) {
                out.add(o);
            }
        }
        return out.build();
    }

    private static OrdinalSet rows(Object p, int size) throws EngineException {
        if (!(p instanceof Collection<?> c)) {
            throw new EngineException("ENG-3001", Kind.REFUSED, "scope-var needs rows: the ordinals of scope-index the scope resolved to");
        }
        OrdinalSet.Builder b = new OrdinalSet.Builder();
        int last = -1;
        boolean sorted = true;
        int[] all = new int[c.size()];
        int i = 0;
        for (Object x : c) {
            int o = ((Number) x).intValue();
            if (o < 0 || o >= size) {
                throw new EngineException("ENG-3001", Kind.REFUSED, "row " + o + " is not a row of this date's book (0 to " + (size - 1) + ")");
            }
            sorted &= o > last;
            last = o;
            all[i++] = o;
        }
        if (!sorted) {
            java.util.Arrays.sort(all);
        }
        int prev = -1;
        for (int o : all) {
            if (o != prev) {
                b.add(o);
            }
            prev = o;
        }
        return b.build();
    }

    private static String text(Columns c, String column, int row) {
        return c != null && c.has(column) ? c.text(column, row) : null;
    }

    private static double[] toDoubles(List<Integer> l) {
        double[] d = new double[l.size()];
        for (int i = 0; i < d.length; i++) {
            d[i] = l.get(i);
        }
        return d;
    }
}
