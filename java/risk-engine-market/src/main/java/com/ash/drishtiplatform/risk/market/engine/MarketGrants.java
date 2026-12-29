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
import com.ash.drishtiplatform.api.engine.EngineException.Kind;
import com.ash.drishtiplatform.api.engine.Filter;
import com.ash.drishtiplatform.api.engine.Request;
import com.ash.drishtiplatform.api.engine.Visibility;
import com.ash.drishtiplatform.risk.kernel.vector.OrdinalSet;
import com.ash.drishtiplatform.risk.market.calc.VarBook;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * The caller's node grants (ENGINE_SPEC 8.6 rule 8; the engine declares the capability {@code grants}). The one rule: a limited caller's
 * answer is a function of the rows they may see and of nothing else. The grants select the members of the granted nodes of a book (any
 * level: {@code visible}; {@code positions} level: {@code positions}); a node id the date lacks selects nothing. Row rules and grants together
 * are the intersection. A caller with every node ({@link Visibility.Grants#ALL}) takes the paths of a caller without grants, to the bit.
 */
final class MarketGrants {

    private MarketGrants() {
    }

    /** The words a caller hears for single positions or trades their grants do not show (fixed: they name no id and no count). */
    static final String NO_SINGLES = "VaR shows you no single position or trade there: your nodes are given to you at aggregate level";

    /** The words for an output a limited caller is not given (it reads inputs the grants do not cut). */
    static final String CLOSED = "VaR gives this output only to a caller who sees every node";

    /**
     * The outputs a limited caller is refused: they read inputs by desk or node that the grants do not cut (the module refuses them first).
     * {@code basket-var} sums a basket over the whole book: a limited caller asks {@code scope-var} of the basket's scope, over their rows.
     */
    static final Set<String> CLOSED_OUTPUTS = Set.of("official-history", "official-backtest", "official-statistics", "period-stats", "regulatory-report",
            "stress-window", "backtest", "backtest-days", "sensitivity-sum", "sensitivity-ladder", "frtb-sa", "frtb-contributions", "basket-var");

    /** The request's grants: null for a request without them (refused with {@code ENG-4001}: the engine reads grants, nothing is implied). */
    static Visibility.Grants of(Request request) throws EngineException {
        Visibility v = request.visibility();
        if (v == null || v.grants() == null) {
            throw new EngineException("ENG-4001", Kind.NOT_PERMITTED, "the request names no node grants; market-risk reads them (capability grants)");
        }
        return v.grants();
    }

    /** True when the caller sees some nodes only. */
    static boolean limited(Request request) throws EngineException {
        return !of(request).all();
    }

    /** Refuses an output a limited caller is not given. */
    static void admit(Request request, String out) throws EngineException {
        if (CLOSED_OUTPUTS.contains(out) && limited(request)) {
            throw new EngineException("ENG-4003", Kind.NOT_PERMITTED, CLOSED);
        }
    }

    /** The members of the granted nodes of {@code b} ({@code positionsOnly}: of the nodes at positions level); all rows for {@code all}. */
    static OrdinalSet members(Visibility.Grants g, VarBook b, boolean positionsOnly) {
        if (g.all()) {
            return OrdinalSet.range(0, b.tradeCount());
        }
        OrdinalSet out = OrdinalSet.empty();
        for (Map.Entry<String, String> e : g.levels().entrySet()) {
            VarBook.Node n = b.node(e.getKey());
            if (n != null && (!positionsOnly || "positions".equals(e.getValue()))) {
                out = out.or(n.members());
            }
        }
        return out;
    }

    /**
     * The row filters of a book built for a limited caller (the book of their rows only: every node figure the sum of their rows, as a session
     * whose inputs hold only them answers): each input's row rule AND the row's id (its trade, else its position) among the granted members'
     * ids of the book of every row.
     */
    static Filter[] narrowed(Filter[] see, Visibility.Grants g, VarBook all) {
        if (g.all()) {
            return see;
        }
        Set<String> ids = new HashSet<>();
        members(g, all, false).forEach(o -> ids.add(all.tradeId(o)));
        Filter tradeNull = new Filter.Not(new Filter.Range("TRADE_ID", null, null));
        Filter granted = new Filter.Or(List.of(new Filter.In("TRADE_ID", ids), new Filter.And(List.of(tradeNull, new Filter.In("POSITION_ID", ids)))));
        Filter[] out = new Filter[see.length];
        for (int k = 0; k < see.length; k++) {
            out[k] = see[k] == Filter.ALL ? granted : new Filter.And(List.of(see[k], granted));
        }
        return out;
    }
}
