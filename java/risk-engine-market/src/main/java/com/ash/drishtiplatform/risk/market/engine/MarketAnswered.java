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

import com.ash.drishtiplatform.api.engine.Cell;
import com.ash.drishtiplatform.api.engine.EngineException;
import com.ash.drishtiplatform.api.engine.EngineException.Kind;
import com.ash.drishtiplatform.api.engine.Explanation;
import com.ash.drishtiplatform.api.engine.Step;
import com.ash.drishtiplatform.api.engine.Steps;
import com.ash.drishtiplatform.api.engine.Table;
import com.ash.drishtiplatform.risk.kernel.workbook.AnswerBook;
import com.ash.drishtiplatform.risk.market.calc.VarCalc;
import com.ash.drishtiplatform.risk.market.calc.VarMath;
import com.ash.drishtiplatform.tools.xlsx.Sheet;
import com.ash.drishtiplatform.tools.xlsx.Workbook;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * The explain contract for the outputs read from the answer itself: the scope outputs (a row set, through the request's lens), a node
 * output of a basket's own tree or with matured items, node-pvar through a lens, and the official records read as stored. Each cell is
 * explained from its own row: a VaR or ES (or HVAR) from the vector the engine measured it on (ranked worst first, as {@link MarketExplain}
 * explains a node's), a parametric VaR or ES from its row's z, sigma, mean and ES factor; every other cell (a stored record, a period
 * statistic, a contribution, a fitted sigma) is one opaque step that says what it is and names the workbook cell that states it. The
 * workbook part writes the rows (Data) and, on Main, recomputes each ranked figure from its vector ({@code -SMALL}) and states the others.
 */
final class MarketAnswered implements AnswerBook.Part {

    /** The scope outputs explained here. */
    static final Set<String> SCOPES = Set.of("scope-var", "scope-path", "scope-backtest", "scope-contributions", "scope-pcomponents",
            "scope-pvar", "scope-correlation");

    /** The official records' outputs, read as stored. */
    static final Set<String> STORED = Set.of("official-history", "official-statistics");

    /** Outputs whose cells the workbook states from the answer (the components of a node's children, the system baskets' figures). */
    static final Set<String> STATED = Set.of("node-components", "basket-var");

    /** A row's measured vector and the calculator its VaR and ES were read with. */
    record Vector(double[] v, VarCalc calc) {}

    /** The vector of a row of the answer (null: none, the cell is stated). */
    interface Vectors {
        Vector of(int row) throws EngineException;
    }

    private final String output;
    private final Table table;
    private final Vectors vectors;
    private final String[] key;
    private final List<String> measures = new ArrayList<>();
    private final Map<Integer, double[]> written = new LinkedHashMap<>();
    private final Map<Integer, Integer> vectorColumn = new LinkedHashMap<>();
    private int dataFirst;
    private int vectorFirst;
    private int vectorRows;

    MarketAnswered(String output, Table table, List<String> key, Vectors vectors) {
        this.output = output;
        this.table = table;
        this.vectors = vectors;
        this.key = key.toArray(String[]::new);
        table.schema().columns().forEach(c -> {
            if (c.measure()) {
                measures.add(c.name());
            }
        });
    }

    /** True when {@code out} of {@code request} is explained here. */
    static boolean handles(com.ash.drishtiplatform.api.engine.Request request, String out) {
        return SCOPES.contains(out) || STORED.contains(out) || STATED.contains(out) || MarketScopes.nodesOver(request, out)
                || out.equals("node-pvar") && MarketSession.lensed(request);
    }

    // ------------------------------------------------------------------------------------------------------------- explain

    Explanation explain(Cell cell) throws EngineException {
        int row = find(cell);
        String col = cell.column();
        if (!measures.contains(col)) {
            throw new EngineException("ENG-3005", Kind.REFUSED, output + "." + col + " is not a measure of " + output);
        }
        if (table.isNull(col, row)) {
            throw new EngineException("ENG-3005", Kind.REFUSED, "the cell is null: " + output + " has no " + col + " in that row");
        }
        Object value = table.value(col, row);
        double x = ((Number) value).doubleValue();
        Vector vec = ranked(col) == null || vectors == null ? null : vectors.of(row);
        if (vec != null) {
            List<Step> steps = rankedSteps(vec, ranked(col), x);
            if (steps != null) {
                return new Explanation(cell, value, steps);
            }
        }
        List<Step> fit = parametric(row, col, x);
        if (fit != null) {
            return new Explanation(cell, value, fit);
        }
        Step s = Steps.opaque(col.toLowerCase(Locale.ROOT), output + " " + col + " of row " + row, why(col) + "; the workbook states the engine's value",
                "Main!" + Cell.outName(output, col) + (row == 0 ? "" : " (row " + row + ")"), value);
        return new Explanation(cell, value, List.of(s));
    }

    /** VAR or ES when the column is a figure ranked from a vector (HVAR: the historical VaR beside a parametric fit); else null. */
    private static String ranked(String col) {
        return switch (col) {
            case "VAR", "HVAR" -> "VAR";
            case "ES" -> "ES";
            default -> null;
        };
    }

    /** The row of the answer the cell's key names. */
    private int find(Cell cell) throws EngineException {
        for (int r = 0; r < table.rows(); r++) {
            boolean match = true;
            for (String k : key) {
                String want = cell.key().get(k);
                String got = text(table.value(k, r));
                if (want == null ? got != null : !want.equals(got)) {
                    match = false;
                    break;
                }
            }
            if (match) {
                return r;
            }
        }
        throw new EngineException("ENG-3005", Kind.REFUSED, "the cell is not in this request's answer");
    }

    private static String text(Object v) {
        if (v == null) {
            return null;
        }
        if (v instanceof Double d && d == Math.rint(d) && Math.abs(d) < 1e15) {
            return Long.toString((long) (double) d);
        }
        return v.toString();
    }

    /**
     * A VaR or ES read from {@code vec}, worst first: the scenario at rank k (VaR; the interpolated rule between two ranks) or the sum of
     * the k worst (ES), then the figure; null when the vector does not give the cell (within relative 1e-12): the cell is stated instead.
     */
    private static List<Step> rankedSteps(Vector vec, String measure, double cell) {
        double[] v = vec.v();
        VarCalc calc = vec.calc();
        int n = v.length;
        if (n == 0) {
            return null;
        }
        VarCalc.Measures ms = calc.measures(v);
        List<Map<String, Object>> rows = new ArrayList<>();
        List<Step> steps;
        if ("VAR".equals(measure)) {
            double worst;
            if (calc.rule() == VarMath.RankRule.INTERPOLATED) {
                double pos = n * (1.0 - calc.confidence());
                int lo = Math.max(1, (int) Math.floor(pos));
                int hi = Math.min(n, lo + 1);
                double w = Math.min(1.0, Math.max(0.0, pos - lo));
                rows.add(row(lo, ms.order()[lo - 1], (1 - w) * v[ms.order()[lo - 1]]));
                rows.add(row(hi, ms.order()[hi - 1], w * v[ms.order()[hi - 1]]));
                worst = (1 - w) * v[ms.order()[lo - 1]] + w * v[ms.order()[hi - 1]];
            } else {
                int k = VarMath.rank(n, calc.confidence());
                rows.add(row(k, ms.order()[k - 1], v[ms.order()[k - 1]]));
                worst = v[ms.order()[k - 1]];
            }
            if (!close(-worst, cell)) {
                return null;
            }
            steps = List.of(
                    Steps.of("worst", "The P&L at rank k of " + n + " scenarios, worst first (k = ceil(N (1 - " + calc.confidence() + ")))",
                            "sum($.rows, 'PNL')", Map.of("rows", rows), worst),
                    Steps.of("var", "VaR is the loss there", "0 - step.worst", Map.of(), cell));
        } else {
            int k = VarMath.rank(n, calc.esConfidence());
            double s = 0;
            for (int i = 0; i < k; i++) {
                rows.add(row(i + 1, ms.order()[i], v[ms.order()[i]]));
                s += v[ms.order()[i]];
            }
            if (!close(-s / k, cell)) {
                return null;
            }
            steps = List.of(
                    Steps.of("tail", "The sum of the " + k + " worst of " + n + " scenario P&Ls (k = ceil(N (1 - " + calc.esConfidence() + ")))",
                            "sum($.rows, 'PNL')", Map.of("rows", rows), s),
                    Steps.of("es", "ES is minus their mean", "0 - step.tail / $.k", Map.of("k", (long) k), cell));
        }
        return steps;
    }

    private static Map<String, Object> row(int rank, int scenario, double pnl) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("RANK", (long) rank);
        m.put("SCENARIO", (long) scenario);
        m.put("PNL", pnl);
        return m;
    }

    /** PVAR = z sigma - mean and PES = sigma times the ES factor - mean, from the row's own fit; null when the row has no fit or differs. */
    private List<Step> parametric(int row, String col, double cell) {
        if (!(col.equals("PVAR") || col.equals("PES")) || table.schema().column("SIGMA") == null || table.schema().column("MU") == null) {
            return null;
        }
        String f = col.equals("PVAR") ? "Z" : "ES_FACTOR";
        if (table.schema().column(f) == null || table.isNull(f, row) || table.isNull("SIGMA", row) || table.isNull("MU", row)) {
            return null;
        }
        double z = ((Number) table.value(f, row)).doubleValue();
        double sigma = ((Number) table.value("SIGMA", row)).doubleValue();
        double mu = ((Number) table.value("MU", row)).doubleValue();
        double got = col.equals("PVAR") ? z * sigma - mu : sigma * z - mu;
        if (!close(got, cell)) {
            return null;
        }
        Map<String, Object> given = new LinkedHashMap<>();
        given.put(col.equals("PVAR") ? "z" : "factor", z);
        given.put("sigma", sigma);
        given.put("mu", mu);
        return List.of(col.equals("PVAR")
                ? Steps.of("pvar", "PVaR = z sigma - mean, the row's normal fit (z the normal quantile at the confidence; sigma and mean of the scope's P&L)",
                        "$.z * $.sigma - $.mu", given, cell)
                : Steps.of("pes", "PES = sigma phi(z_ES)/(1 - c_ES) - mean, the row's normal fit", "$.sigma * $.factor - $.mu", given, cell));
    }

    private static boolean close(double a, double b) {
        return a == b || Math.abs(a - b) <= 1e-12 * Math.max(Math.abs(a), Math.abs(b));
    }

    /** What a stated cell is. */
    private String why(String col) {
        if (output.equals("official-history")) {
            return "the node's official " + col + " of the date, read as stored (var-history: the date's latest result version)";
        }
        if (output.equals("official-statistics")) {
            return switch (col) {
                case "PERIOD_END" -> "the node's last official record of the period (END_DATE), read as stored";
                case "AVERAGE" -> "the mean of the node's official records of the period (RECORDS of them), read as stored";
                case "HIGH" -> "the node's highest official record of the period (HIGH_DATE), read as stored";
                case "LOW" -> "the node's lowest official record of the period (LOW_DATE), read as stored";
                case "AVERAGE_N" -> "the mean of the node's newest AVERAGE_N_RECORDS official VaRs to the period end, read as stored";
                case "STRESSED_AVERAGE" -> "the mean of the node's stored stressed VaRs of the STRESS_WEEKS weeks to the period end (STRESSED_DATES)";
                default -> "a statistic of the node's official records, read as stored";
            };
        }
        return switch (output) {
            case "scope-contributions" -> "the part's " + col + " in the set's P&L (VarCalc.contributions: standalone the part's own figure, component "
                    + "averaged over the ranks around k and scaled to the set's figure, incremental the set's VaR less the set without the part)";
            case "scope-pcomponents" -> "the part's " + col + " against the set's normal fit (ParametricVar.component)";
            case "scope-correlation" -> "the " + col + " of the set's scenario P&L against the other set's (both on the same scenarios)";
            default -> col.equals("SIGMA") ? "the standard deviation of the scope's scenario P&L (ParametricVar.of; through a lens by its rule)"
                    : col + " of the scope's P&L through the request's lens (VarLens.measures)";
        };
    }

    // ------------------------------------------------------------------------------------------------------------- workbook

    @Override
    public int data(Sheet data, int first) {
        dataFirst = first;
        Sheet h = data.row(first).text(0, output, "header");
        for (int i = 0; i < key.length; i++) {
            h.text(i + 1, key[i], "header");
        }
        for (int m = 0; m < measures.size(); m++) {
            h.text(key.length + 1 + m, measures.get(m), "header");
        }
        for (int r = 0; r < table.rows(); r++) {
            Sheet s = data.row(first + 1 + r).number(0, (long) r, "int");
            for (int i = 0; i < key.length; i++) {
                put(s, i + 1, table.value(key[i], r));
            }
            for (int m = 0; m < measures.size(); m++) {
                put(s, key.length + 1 + m, table.value(measures.get(m), r));
            }
        }
        int last = first + table.rows();
        // the vectors the ranked figures are read from, one column per row
        vectorRows = 0;
        for (int r = 0; r < table.rows(); r++) {
            Vector vec = null;
            try {
                vec = vectors == null || !hasRanked() ? null : vectors.of(r);
            } catch (EngineException e) {
                vec = null;
            }
            if (vec != null && vec.v().length > 0) {
                written.put(r, vec.v());
                vectorRows = Math.max(vectorRows, vec.v().length);
            }
        }
        if (written.isEmpty()) {
            return last;
        }
        vectorFirst = last + 2;
        Sheet vh = data.row(vectorFirst).text(0, "SCENARIO", "header");
        int c = 1;
        for (int r : written.keySet()) {
            vectorColumn.put(r, c);
            vh.text(c++, output + " row " + r, "header");
        }
        for (int j = 0; j < vectorRows; j++) {
            Sheet s = data.row(vectorFirst + 1 + j).number(0, (long) j, "int");
            for (Map.Entry<Integer, double[]> e : written.entrySet()) {
                if (j < e.getValue().length) {
                    s.number(vectorColumn.get(e.getKey()), e.getValue()[j], "decimal");
                }
            }
        }
        return vectorFirst + vectorRows;
    }

    private boolean hasRanked() {
        return measures.stream().anyMatch(m -> ranked(m) != null);
    }

    private static void put(Sheet s, int col, Object v) {
        if (v instanceof Number n) {
            s.number(col, n.doubleValue(), "decimal");
        } else if (v instanceof double[] || v == null) {
            s.blank(col, "normal");
        } else {
            s.text(col, String.valueOf(v), "normal");
        }
    }

    @Override
    public int main(Workbook wb, Sheet main, int first) {
        Sheet h = main.row(first).text(0, output, "header");
        for (int m = 0; m < measures.size(); m++) {
            h.text(m + 1, measures.get(m), "header");
        }
        int row = first;
        int named = -1;                                   // the answer row the workbook names by key: the first that has a figure
        Map<String, String> figures = new LinkedHashMap<>();
        for (int r = 0; r < table.rows(); r++) {
            row++;
            Sheet s = main.row(row).text(0, output + " row " + r, "normal");
            for (int m = 0; m < measures.size(); m++) {
                String col = measures.get(m);
                if (table.isNull(col, r)) {
                    continue;
                }
                double x = ((Number) table.value(col, r)).doubleValue();
                String formula = AnswerBook.cell(key.length + 1 + m, dataFirst + 1 + r);
                String recomputed = recompute(r, col, x);
                s.formula(m + 1, recomputed != null ? recomputed : formula, x, "decimal");
                if (named < 0) {
                    named = r;
                }
                if (named == r) {
                    figures.put(col, "$" + AnswerBook.letters(m + 1) + "$" + row);
                }
            }
        }
        return AnswerBook.named(wb, main, row, output, named < 0 ? Map.of() : AnswerBook.keyOf(table, named), figures);
    }

    /** A ranked figure recomputed from its row's vector ({@code -SMALL} at rank k; ES minus the mean of the k smallest); null: stated. */
    private String recompute(int r, String col, double cell) {
        String measure = ranked(col);
        double[] v = written.get(r);
        if (measure == null || v == null) {
            return null;
        }
        Vector vec;
        try {
            vec = vectors.of(r);
        } catch (EngineException e) {
            return null;
        }
        if (rankedSteps(vec, measure, cell) == null) {
            return null;
        }
        VarCalc calc = vec.calc();
        int n = v.length;
        int c = vectorColumn.get(r);
        String range = AnswerBook.range(c, vectorFirst + 1, vectorFirst + n);
        if ("VAR".equals(measure)) {
            if (calc.rule() == VarMath.RankRule.INTERPOLATED) {
                double pos = n * (1.0 - calc.confidence());
                int lo = Math.max(1, (int) Math.floor(pos));
                int hi = Math.min(n, lo + 1);
                double w = Math.min(1.0, Math.max(0.0, pos - lo));
                return "-((1-" + w + ")*SMALL(" + range + "," + lo + ")+" + w + "*SMALL(" + range + "," + hi + "))";
            }
            return "-SMALL(" + range + "," + VarMath.rank(n, calc.confidence()) + ")";
        }
        int k = VarMath.rank(n, calc.esConfidence());
        return "-" + MarketWorkbook.worstSum(range, k) + "/" + k;
    }
}
