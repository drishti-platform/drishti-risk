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
package com.ash.drishtiplatform.risk.ccr.engine;

import com.ash.drishtiplatform.api.engine.Control;
import com.ash.drishtiplatform.api.engine.EngineException;
import com.ash.drishtiplatform.api.engine.Inputs;
import com.ash.drishtiplatform.api.engine.Missing;
import com.ash.drishtiplatform.api.engine.Snapshot;
import com.ash.drishtiplatform.quant.exposure.TenorBucket;
import com.ash.drishtiplatform.risk.kernel.io.InputRows;
import com.ash.drishtiplatform.risk.kernel.io.InputRows.Spec;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;

/**
 * The CCR engine's inputs beyond the paths and the terms, read at the first output that needs them (never at the open of a session that
 * does not ask for them), in the canonical order (each sorted by its key): {@link Limits}, the credit limits with their tenor buckets (the
 * counterparty summary, the tree and the pre-deal check). Each is optional; an output that needs one that is absent answers NOT_FOUND
 * naming it. What is derived from the rows once is session state, kept with it and released with the session (ENGINE_SPEC 8.6 rule 5).
 */
final class CcrExtras {

    static final String LIMIT = "credit-limit";
    static final String BUCKET = "credit-limit-bucket";

    static final Map<String, Spec> SPECS = Map.of(
            LIMIT, new Spec(LIMIT, "risk/credit-limit@1", List.of("LIMIT_ID"), List.of("LIMIT_ID", "COUNTERPARTY", "LIMIT"), Set.of("LIMIT")),
            BUCKET, new Spec(BUCKET, "risk/credit-limit-bucket@1", List.of("LIMIT_ID", "BUCKET"), List.of("LIMIT_ID", "BUCKET", "LIMIT"), Set.of("LIMIT")));

    /** The inputs of the group. */
    static final List<String> LIMIT_INPUTS = List.of(LIMIT, BUCKET);

    /** A counterparty's credit limit: its id, amount (USD), measure and tenor buckets. */
    record Limit(String id, String counterparty, double amount, String measure, List<TenorBucket> buckets) {}

    private CcrExtras() {
    }

    /** The credit limits by counterparty (the first by id: one per counterparty) and what of them the date does not have. */
    record Limits(Map<String, Limit> limits, Map<String, Missing> missing) {

        static Limits read(Snapshot snapshot, Inputs inputs, Control control) throws EngineException {
            Map<String, Missing> missing = new TreeMap<>();
            List<Map<String, Object>> limitRows = InputRows.read(SPECS.get(LIMIT), inputs, snapshot, missing, control, List.of());
            List<Map<String, Object>> bucketRows = InputRows.read(SPECS.get(BUCKET), inputs, snapshot, missing, control, List.of());
            Map<String, List<TenorBucket>> buckets = new TreeMap<>();
            for (Map<String, Object> r : bucketRows) {
                double v = InputRows.number(r, "LIMIT");
                TenorBucket b = Double.isNaN(v) || v <= 0 ? null : TenorBucket.of(InputRows.text(r, "BUCKET"), v);
                if (b != null) {
                    buckets.computeIfAbsent(InputRows.text(r, "LIMIT_ID"), x -> new ArrayList<>()).add(b);
                }
            }
            Map<String, Limit> limits = new TreeMap<>();
            for (Map<String, Object> r : limitRows) {
                double amount = InputRows.number(r, "LIMIT");
                String cp = InputRows.text(r, "COUNTERPARTY");
                if (cp == null || !(amount > 0)) {
                    continue;
                }
                String id = InputRows.text(r, "LIMIT_ID");
                List<TenorBucket> bs = new ArrayList<>(buckets.getOrDefault(id, List.of()));
                bs.sort((a, b) -> Double.compare(a.from(), b.from()));
                limits.putIfAbsent(cp, new Limit(id, cp, amount, InputRows.text(r, "MEASURE"), List.copyOf(bs)));
            }
            return new Limits(Map.copyOf(limits), Map.copyOf(missing));
        }

        long bytes() {
            return 256L * limits.size();
        }
    }
}
