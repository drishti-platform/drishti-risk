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
package com.ash.drishtiplatform.risk.ccr.engine;

import com.ash.drishtiplatform.api.engine.Control;
import com.ash.drishtiplatform.api.engine.Descriptor;
import com.ash.drishtiplatform.api.engine.EngineException;
import com.ash.drishtiplatform.api.engine.Request;
import com.ash.drishtiplatform.api.engine.Table;
import com.ash.drishtiplatform.api.engine.Tables;
import com.ash.drishtiplatform.risk.ccr.calc.ExposureBook;
import com.ash.drishtiplatform.risk.ccr.calc.ExposureCalc;
import com.ash.drishtiplatform.quant.exposure.ExposureGrid;
import com.ash.drishtiplatform.quant.exposure.ExposureMath;
import java.util.ArrayList;
import java.util.List;

/**
 * The figures of Drishti's official exposure record (EXPOSURE_GUIDE.md section 20) for the scopes the host names: each scope evaluated as
 * {@code exposure-summary} evaluates it (no interactive limit: the batch's), its figures at the configured confidences 95% and 99% and its
 * peak date at the request's confidence, its profile at every primary point; and each trade's EE contribution at every primary point from
 * its netting set's exposure (the record's audit of who drove the exposure), as Drishti's capture computes them. A scope the book cannot
 * answer is a row with its note, never a partial figure. The record itself (its versions, store, published tables) is the host's.
 */
final class CcrOfficial {

    /** One scope evaluated, or its note. */
    record Scope(String scope, ExposureCalc.Result result, String note) {}

    /** How the session evaluates a scope (the request's book, groups and measure parameters). */
    interface Scopes {
        ExposureCalc.Result evaluate(String scope) throws EngineException;
    }

    /** How the session evaluates a set of trades the host resolved (each netting set whole or partial, never standalone). */
    interface Members {
        ExposureCalc.Result evaluate(List<String> trades) throws EngineException;
    }

    private final Descriptor descriptor;

    CcrOfficial(Descriptor descriptor) {
        this.descriptor = descriptor;
    }

    /** How the session reads the run's trade index ({@code trade-index}), at the first request that names its rows. */
    interface Index {
        List<String> trades() throws EngineException;
    }

    /**
     * The scopes of {@code scopes} (a list), in order; each evaluated, or noted when the book cannot answer it. A scope the host resolved is
     * its trades: row sets of {@code trade-index} ({@code member-rows}, each scope's ordinals ended by -1, named in {@code member-scopes};
     * a name given twice is the union), else {@code scope-members} rows (SCOPE, TRADE_ID).
     */
    List<Scope> evaluate(Request request, Scopes s, Members m, Index index, Control control) throws EngineException {
        List<Scope> out = new ArrayList<>();
        Object asked = request.param("scopes");
        if (!(asked instanceof List<?> l)) {
            return out;
        }
        java.util.Map<String, List<String>> members = rowSets(request, index);
        if (members.isEmpty() && request.param("scope-members") instanceof Table t) {
            for (int i = 0; i < t.rows(); i++) {
                Object sc = t.value("SCOPE", i);
                Object tr = t.value("TRADE_ID", i);
                if (sc != null && tr != null) {
                    members.computeIfAbsent(sc.toString(), x -> new ArrayList<>()).add(tr.toString());
                }
            }
        }
        for (Object o : l) {
            control.check();
            String scope = String.valueOf(o).strip();
            try {
                List<String> ms = members.get(scope);
                out.add(new Scope(scope, ms != null ? m.evaluate(ms) : s.evaluate(scope), null));
            } catch (EngineException | IllegalArgumentException | IllegalStateException e) {
                out.add(new Scope(scope, null, e.getMessage()));
            }
        }
        return out;
    }

    /** The host's row sets of {@code trade-index} ({@code member-rows}, {@code member-scopes}) as each scope's trade ids, ascending; empty when not given. */
    static java.util.Map<String, List<String>> rowSets(Request request, Index index) throws EngineException {
        java.util.Map<String, List<String>> out = new java.util.LinkedHashMap<>();
        if (!(request.param("member-rows") instanceof java.util.Collection<?> all) || all.isEmpty()) {
            return out;
        }
        List<String> trades = index.trades();
        List<String> names = new ArrayList<>();
        if (request.param("member-scopes") instanceof java.util.Collection<?> ns) {
            ns.forEach(x -> names.add(String.valueOf(x).strip()));
        }
        java.util.Map<String, java.util.BitSet> sets = new java.util.LinkedHashMap<>();
        java.util.BitSet one = new java.util.BitSet();
        int part = 0;
        boolean open = false;
        for (Object x : all) {
            int o = ((Number) x).intValue();
            if (o >= 0) {
                if (o >= trades.size()) {
                    throw new EngineException("RSK-3106", EngineException.Kind.REFUSED, "member-rows names the row " + o + "; trade-index has "
                            + trades.size() + " rows");
                }
                one.set(o);
                open = true;
                continue;
            }
            if (o != -1 || part >= names.size()) {
                throw new EngineException("RSK-3106", EngineException.Kind.REFUSED, "member-rows is each scope's rows of trade-index ended by -1, "
                        + "one scope a name of member-scopes (" + names.size() + " named)");
            }
            sets.computeIfAbsent(names.get(part++), k -> new java.util.BitSet()).or(one);
            one = new java.util.BitSet();
            open = false;
        }
        if (open || part != names.size()) {
            throw new EngineException("RSK-3106", EngineException.Kind.REFUSED, "member-rows holds " + part + " scopes ended by -1"
                    + (open ? " and rows not ended" : "") + "; member-scopes names " + names.size());
        }
        sets.forEach((k, b) -> out.put(k, b.stream().mapToObj(trades::get).toList()));
        return out;
    }

    Table table(ExposureBook b, List<Scope> scopes, double q) {
        ExposureGrid g = b.grid();
        Tables.Builder t = Tables.of(descriptor.schema("exposure-official"));
        for (Scope s : scopes) {
            if (s.result() == null) {
                t.row(s.scope(), null, null, null, null, null, null, null, null, null, null, "", s.note());
                continue;
            }
            ExposureMath.Stats st = s.result().stats;
            int q95 = st.at(0.95);
            int q99 = st.at(0.99);
            int qa = st.at(q);
            String peak = qa < 0 || st.peakAt[qa] < 0 ? null : g.date(g.primaryAt(st.peakAt[qa])).toString();
            t.row(s.scope(), (long) s.result().pieces.size(), (long) s.result().partialSets(), (long) s.result().trades.size(), st.ce, st.epe, st.eepe,
                    st.peakEe, q95 < 0 ? null : st.peakPfe[q95], q99 < 0 ? null : st.peakPfe[q99], peak, String.join(",", s.result().flags), null);
        }
        return t.build();
    }

    Table profile(ExposureBook b, List<Scope> scopes) {
        ExposureGrid g = b.grid();
        Tables.Builder t = Tables.of(descriptor.schema("exposure-official-profile"));
        for (Scope s : scopes) {
            if (s.result() == null) {
                continue;
            }
            ExposureMath.Stats st = s.result().stats;
            int q95 = st.at(0.95);
            int q99 = st.at(0.99);
            for (int i = 0; i < g.primaryCount(); i++) {
                int k = g.primaryAt(i);
                t.row(s.scope(), (long) i, g.date(k).toString(), g.tenor(k), st.ee[i], st.ene[i], st.eee[i], q95 < 0 ? null : st.pfe[q95][i],
                        q99 < 0 ? null : st.pfe[q99][i]);
            }
        }
        return t.build();
    }

    /**
     * Every trade's EE contribution at each primary point (its part of its netting set's exposure, the mean over the paths), every netting
     * set with paths in the book's order, each set's trades in the calculation's order ({@code ORDER}).
     */
    Table tradeEe(ExposureBook b, Scopes s, ExposureBook.TradePaths paths, Control control) throws EngineException {
        Tables.Builder t = Tables.of(descriptor.schema("exposure-trade-ee"));
        int p = b.paths();
        long order = 0;
        for (ExposureBook.SetInfo si : b.sets()) {
            control.check();
            ExposureCalc.Result r = s.evaluate("NSET:" + si.id());
            for (ExposureCalc.Part pt : ExposureCalc.parts(r, "trade", paths)) {
                for (int i = 0; i < b.grid().primaryCount(); i++) {
                    double sum = 0;
                    for (int j = 0; j < p; j++) {
                        sum += pt.x()[i * p + j];
                    }
                    t.row(pt.key(), si.id(), (long) i, order, sum / p);
                }
                order++;
            }
        }
        return t.build();
    }
}
