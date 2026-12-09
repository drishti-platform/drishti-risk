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

import com.ash.drishtiplatform.api.engine.Control;
import com.ash.drishtiplatform.api.engine.EngineException;
import com.ash.drishtiplatform.api.engine.Inputs;
import com.ash.drishtiplatform.api.engine.Missing;
import com.ash.drishtiplatform.api.engine.Snapshot;
import com.ash.drishtiplatform.risk.kernel.io.InputRows;
import com.ash.drishtiplatform.risk.kernel.io.InputRows.Spec;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;

/**
 * The inputs of the market-risk engine beyond the scenario vectors, each read once at the first output that needs it (never all nine for
 * one output) and kept in the canonical order (each sorted by its key): the official records of earlier dates and the desk P&amp;L (backtesting, period statistics, the reports), the
 * long P&amp;L histories (the stress window selection), the sensitivity elements with their factor dictionary, the DRC and RRAO rows and
 * the FX mids (FRTB-SA, the ladders and the sums), and the report rows. Every one is optional; an output that needs one that is absent
 * answers NOT_FOUND naming it.
 */
final class MarketExtras {

    static final String HISTORY = "var-history";
    static final String DESK_PNL = "desk-pnl";
    static final String PNL_HISTORY = "pnl-history";
    static final String SENSITIVITY = "sensitivity-element";
    static final String FACTOR = "risk-factor";
    static final String DEFAULT_RISK = "default-risk";
    static final String RESIDUAL_RISK = "residual-risk";
    static final String FX_SPOT = "fx-spot";
    static final String REPORT_ROW = "report-row";

    static final Map<String, Spec> SPECS = Map.of(
            HISTORY, new Spec(HISTORY, "risk/var-official@1", List.of("BUSINESS_DATE", "NODE_ID", "RESULT_VERSION"),
                    List.of("BUSINESS_DATE", "NODE_ID", "VAR"), Set.of("RESULT_VERSION", "VAR", "ES", "CONFIDENCE", "SVAR", "SES", "HYPO_PNL", "BACKTEST_CONFIDENCE", "BACKTEST_VAR")),
            DESK_PNL, new Spec(DESK_PNL, "risk/desk-pnl@1", List.of("DESK_PNL_ID"), List.of("BUSINESS_DATE", "DESK_ID"),
                    Set.of("ACTUAL_PNL", "HYPOTHETICAL_PNL")),
            PNL_HISTORY, new Spec(PNL_HISTORY, "risk/pnl-history@1", List.of("HISTORY_ID"), List.of("HISTORY_ID", "NODE_ID", "HISTORY_DATES", "PNL"),
                    Set.of()),
            SENSITIVITY, new Spec(SENSITIVITY, "risk/sensitivity-element@1", List.of("SENSITIVITY_ID", "ELEMENT"),
                    List.of("SENSITIVITY_ID", "RISK_FACTOR", "MEASURE", "VALUE"), Set.of("ELEMENT", "VALUE", "SHOCK_SIZE", "IMPLIED_VOL", "NOTIONAL")),
            FACTOR, new Spec(FACTOR, "risk/risk-factor@1", List.of("RISK_FACTOR"), List.of("RISK_FACTOR", "RISK_CLASS"), Set.of()),
            DEFAULT_RISK, new Spec(DEFAULT_RISK, "risk/default-risk@1", List.of("DEFAULT_RISK_ID"), List.of("OBLIGOR", "NOTIONAL"),
                    Set.of("NOTIONAL", "MARKET_VALUE", "CASH_EQUITY_MATURITY")),
            RESIDUAL_RISK, new Spec(RESIDUAL_RISK, "risk/residual-risk@1", List.of("RESIDUAL_RISK_ID"), List.of("TRADE_ID", "GROSS_NOTIONAL"),
                    Set.of("GROSS_NOTIONAL")),
            FX_SPOT, new Spec(FX_SPOT, "market/fx-spot@1", List.of("PAIR"), List.of("PAIR", "MID"), Set.of("MID")),
            REPORT_ROW, new Spec(REPORT_ROW, "risk/report-definition@1", List.of("REPORT_ID", "ROW_ORDER"), List.of("REPORT_ID", "ROW_ORDER"),
                    Set.of("ROW_ORDER")));

    /**
     * One official record of a node on a date (its latest result version), as the backtest and the statistics read it; {@code backtestVar}
     * is the record's VaR at the backtest's other confidence {@code backtestConfidence} (contract 1.6; NaN on a record published before);
     * {@code synthetic} is the record's SYNTHETIC flag (contract 1.7; false when the column is absent: an official record); {@code currency}
     * the reporting currency the record was captured in (CURRENCY, upper case; USD when the column is absent or empty: Drishti keeps each
     * currency's records apart, var/official/&lt;CCY&gt;/, never converted).
     */
    record Official(LocalDate date, String hierarchy, String node, String name, String parent, String level, double var, double es,
            double confidence, double svar, double ses, double hypo, double version, String capture, double backtestConfidence,
            double backtestVar, boolean synthetic, String currency) {

        /** The record's VaR at a confidence: VAR at its own, BACKTEST_VAR at the backtest's other one, else NaN. */
        double varAt(double q) {
            if (Double.isNaN(confidence) || Math.abs(confidence - q) < 1e-9) {
                return var;
            }
            return Double.isFinite(backtestConfidence) && Math.abs(backtestConfidence - q) < 1e-9 ? backtestVar : Double.NaN;
        }
    }

    /** One desk's P&amp;L of a date. */
    record DeskPnl(LocalDate date, String desk, String legalEntity, double actual, double hypothetical, Map<String, Object> row) {}

    /** One node's long P&amp;L history. */
    record History(String id, String hierarchy, String node, String name, String level, String[] dates, double[] pnl, boolean synthetic,
            Map<String, Object> row) {}

    private final Snapshot snapshot;
    private final Inputs inputs;
    /** What is missing of the inputs read so far (shared with the day: {@link MarketDay#missing(String, Control)}). */
    private final Map<String, Missing> missing;
    private final Set<String> loaded = java.util.concurrent.ConcurrentHashMap.newKeySet();
    private final Map<String, Long> held = new java.util.concurrent.ConcurrentHashMap<>();

    private volatile List<Official> officials = List.of();
    private volatile List<DeskPnl> deskPnl = List.of();
    private volatile List<History> histories = List.of();
    private volatile List<Map<String, Object>> sensitivities = List.of();
    private volatile List<Map<String, Object>> factors = List.of();
    private volatile List<Map<String, Object>> defaultRisk = List.of();
    private volatile List<Map<String, Object>> residualRisk = List.of();
    private volatile Map<String, Double> usdPer = Map.of("USD", 1.0);
    private volatile List<Map<String, Object>> reportRows = List.of();

    MarketExtras(Snapshot snapshot, Inputs inputs, Map<String, Missing> missing) {
        this.snapshot = snapshot;
        this.inputs = inputs;
        this.missing = missing;
    }

    /** The inputs read so far (a test and the memory ledger look at it). */
    Set<String> loaded() {
        return Set.copyOf(loaded);
    }

    /** Whether an input was delivered (an absent DRC or RRAO input is missing, never 0); read at the first ask. */
    boolean present(String input) {
        return loaded.contains(input) && !missing.containsKey(input);
    }

    List<Official> officials() { return got(HISTORY, officials); }

    List<DeskPnl> deskPnl() { return got(DESK_PNL, deskPnl); }

    List<History> histories() { return got(PNL_HISTORY, histories); }

    List<Map<String, Object>> sensitivities() { return got(SENSITIVITY, sensitivities); }

    List<Map<String, Object>> factors() { return got(FACTOR, factors); }

    List<Map<String, Object>> defaultRisk() { return got(DEFAULT_RISK, defaultRisk); }

    List<Map<String, Object>> residualRisk() { return got(RESIDUAL_RISK, residualRisk); }

    Map<String, Double> usdPer() { return got(FX_SPOT, usdPer); }

    List<Map<String, Object>> reportRows() { return got(REPORT_ROW, reportRows); }

    private <T> T got(String input, T value) {
        if (!loaded.contains(input)) {
            throw new IllegalStateException(input + " is read when a request names what it needs (MarketSession.missing), before any use");
        }
        return value;
    }

    /**
     * Drops what was read (warm: read again at the next need, heap review item 3) and answers the bytes it held. The caller holds the
     * session's reading lock alone: no ask is between its {@link #ensure} and its use. The FX spot rates stay (a few bytes, every ask's).
     */
    synchronized long drop() {
        long b = 0;
        for (String input : List.copyOf(loaded)) {
            if (input.equals(FX_SPOT)) {
                continue;
            }
            loaded.remove(input);
            missing.remove(input);
            Long h = held.remove(input);
            b += h == null ? 0 : h;
            switch (input) {
                case HISTORY -> officials = List.of();
                case DESK_PNL -> deskPnl = List.of();
                case PNL_HISTORY -> histories = List.of();
                case SENSITIVITY -> sensitivities = List.of();
                case FACTOR -> factors = List.of();
                case DEFAULT_RISK -> defaultRisk = List.of();
                case RESIDUAL_RISK -> residualRisk = List.of();
                case REPORT_ROW -> reportRows = List.of();
                default -> { }
            }
        }
        return b;
    }

    /** Reads one input at its first need; a later call finds it kept. What is missing of it is recorded. */
    synchronized void ensure(String input, Control control) throws EngineException {
        if (loaded.contains(input)) {
            return;
        }
        Spec s = SPECS.get(input);
        Map<String, Missing> m = new TreeMap<>();
        List<Map<String, Object>> rows = InputRows.read(s, inputs, snapshot, m, control, input.equals(PNL_HISTORY) ? List.of("PNL") : List.of());
        long bytes = 0;
        switch (input) {
            case HISTORY -> {
                officials = officials(rows);
                bytes = 256L * officials.size();                    // the rows are dropped: only the record is kept
            }
            case DESK_PNL -> {
                deskPnl = deskPnl(rows);
                Map<Object, Boolean> seen = new java.util.IdentityHashMap<>();
                for (DeskPnl d : deskPnl) {
                    bytes += 72 + rowBytes(d.row(), seen);               // the row stays: a visibility filter tests any column of it
                }
            }
            case PNL_HISTORY -> {
                histories = histories(rows, inputs, control, m);
                Map<Object, Boolean> seen = new java.util.IdentityHashMap<>();
                for (History h : histories) {
                    bytes += 96 + 16L + 8L * h.pnl().length + 16L + 4L * h.dates().length;
                    for (String d : h.dates()) {
                        bytes += d == null || seen.put(d, Boolean.TRUE) != null ? 0 : 40 + d.length();
                    }
                    bytes += rowBytes(h.row(), seen);
                }
            }
            case SENSITIVITY -> {
                sensitivities = List.copyOf(rows);
                bytes = kept(rows);
            }
            case FACTOR -> {
                factors = List.copyOf(rows);
                bytes = kept(rows);
            }
            case DEFAULT_RISK -> {
                defaultRisk = List.copyOf(rows);
                bytes = kept(rows);
            }
            case RESIDUAL_RISK -> {
                residualRisk = List.copyOf(rows);
                bytes = kept(rows);
            }
            case REPORT_ROW -> {
                reportRows = List.copyOf(rows);
                bytes = kept(rows);
            }
            case FX_SPOT -> {
                usdPer = usdPer(rows);
                bytes = 96L * usdPer.size();
            }
            default -> throw new IllegalArgumentException(input);
        }
        held.put(input, bytes);
        missing.putAll(m);
        loaded.add(input);
    }

    private static long kept(List<Map<String, Object>> rows) {
        long b = 16L + 4L * rows.size();
        Map<Object, Boolean> seen = new java.util.IdentityHashMap<>();
        for (Map<String, Object> r : rows) {
            b += rowBytes(r, seen);
        }
        return b;
    }

    private static List<Official> officials(List<Map<String, Object>> rows) {
        // the official records: the latest result version of each node and date (rows sorted by date, node, version: the last wins)
        Map<String, Official> latest = new TreeMap<>();
        for (Map<String, Object> r : rows) {
            String d = InputRows.text(r, "BUSINESS_DATE");
            String node = InputRows.text(r, "NODE_ID");
            if (d == null || node == null) {
                continue;
            }
            double conf = InputRows.number(r, "CONFIDENCE");
            String ccy = InputRows.text(r, "CURRENCY");
            ccy = ccy == null || ccy.isBlank() ? "USD" : ccy.strip().toUpperCase(java.util.Locale.ROOT);
            latest.put(d.substring(0, 10) + "|" + node + "|" + conf + "|" + ccy, new Official(LocalDate.parse(d.substring(0, 10)), InputRows.text(r, "HIERARCHY"),
                    node, InputRows.text(r, "NODE_NAME"), InputRows.text(r, "PARENT_ID"), InputRows.text(r, "LEVEL"), InputRows.number(r, "VAR"),
                    InputRows.number(r, "ES"), conf, InputRows.number(r, "SVAR"), InputRows.number(r, "SES"), InputRows.number(r, "HYPO_PNL"),
                    InputRows.number(r, "RESULT_VERSION"), InputRows.text(r, "CAPTURE_ID"), InputRows.number(r, "BACKTEST_CONFIDENCE"),
                    InputRows.number(r, "BACKTEST_VAR"), InputRows.flag(r, "SYNTHETIC"), ccy));
        }
        return List.copyOf(latest.values());
    }

    private static List<DeskPnl> deskPnl(List<Map<String, Object>> rows) {
        List<DeskPnl> desk = new ArrayList<>();
        for (Map<String, Object> r : rows) {
            String d = InputRows.text(r, "BUSINESS_DATE");
            double a = InputRows.number(r, "ACTUAL_PNL");
            double h = InputRows.number(r, "HYPOTHETICAL_PNL");
            if (d != null && (Double.isFinite(a) || Double.isFinite(h))) {
                desk.add(new DeskPnl(LocalDate.parse(d.substring(0, 10)), InputRows.text(r, "DESK_ID"), InputRows.text(r, "LEGAL_ENTITY"), a, h, r));
            }
        }
        return List.copyOf(desk);
    }

    private static List<History> histories(List<Map<String, Object>> rows, Inputs inputs, Control control, Map<String, Missing> m)
            throws EngineException {
        List<History> hist = new ArrayList<>();
        if (!m.containsKey(PNL_HISTORY)) {
            Spec s = SPECS.get(PNL_HISTORY);
            Map<String, double[]> v = InputRows.vectors(s, "PNL", inputs, control);
            for (Map<String, Object> r : rows) {
                double[] pnl = v.get(InputRows.key(r, s.key()));
                List<String> dates = InputRows.list(r.get("HISTORY_DATES"));
                if (pnl == null || dates.size() != pnl.length) {
                    continue;                                            // a history whose dates and values disagree is not used
                }
                hist.add(new History(InputRows.text(r, "HISTORY_ID"), InputRows.text(r, "HIERARCHY"), InputRows.text(r, "NODE_ID"),
                        InputRows.text(r, "NAME"), InputRows.text(r, "LEVEL"), dates.toArray(String[]::new), pnl, InputRows.flag(r, "SYNTHETIC"), r));
            }
        }
        return List.copyOf(hist);
    }

    private static Map<String, Double> usdPer(List<Map<String, Object>> rows) {
        Map<String, Double> usdPer = new TreeMap<>();
        usdPer.put("USD", 1.0);
        for (Map<String, Object> r : rows) {
            String p = String.valueOf(InputRows.text(r, "PAIR")).replace("FX-", "").replace("/", "").toUpperCase(java.util.Locale.ROOT);
            double mid = InputRows.number(r, "MID");
            if (!(mid > 0) || p.length() != 6) {
                continue;
            }
            if (p.endsWith("USD")) {
                usdPer.put(p.substring(0, 3), mid);
            } else if (p.startsWith("USD")) {
                usdPer.put(p.substring(3), 1 / mid);
            }
        }
        return Map.copyOf(usdPer);
    }

    /**
     * What a kept row map holds on the heap (a HashMap of the kernel's row reader: header, table, a node an entry, a String or a Double a
     * value; the column names are shared, and a String held by many rows counts once: {@code seen} is its identity set). A counted figure, not a probe: the ledger of the host holds what the session says it holds.
     */
    static long rowBytes(Map<String, Object> row, Map<Object, Boolean> seen) {
        int n = row.size();
        int cap = 16;
        while (cap * 0.75 < n) {
            cap <<= 1;
        }
        long b = 48 + 16 + 4L * cap + 32L * n;
        for (Object v : row.values()) {
            b += v instanceof String s ? (seen.put(s, Boolean.TRUE) == null ? 24 + 16 + s.length() : 0) : 16;
        }
        return b;
    }

    /** Bytes held by the inputs read so far (each input counts only once it is read). */
    long bytes() {
        long b = 0;
        for (long x : held.values()) {
            b += x;
        }
        return b;
    }
}
