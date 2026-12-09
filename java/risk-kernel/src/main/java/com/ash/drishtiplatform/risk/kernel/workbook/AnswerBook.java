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
package com.ash.drishtiplatform.risk.kernel.workbook;

import com.ash.drishtiplatform.tools.xlsx.Sheet;
import com.ash.drishtiplatform.tools.xlsx.Workbook;
import com.ash.drishtiplatform.api.engine.Cell;
import com.ash.drishtiplatform.api.engine.Table;
import java.io.OutputStream;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;


/**
 * The formula workbook of an engine answer (ENGINE_SPEC 8.3 rule 5), made of one part per output asked: every part writes its values,
 * values only, as a block of the sheet {@code Data} (the blocks one under the other, a blank row between), then its figures as formulas
 * over its block in a section of the sheet {@code Main}, with the engine's value cached beside each formula and the defined names
 * {@code OUT_<OUTPUT>_<COLUMN>} of the one row it names by its key ({@link #named}). The writer streams, so every part's data is written before any part's formulas. The
 * same request writes the same bytes: the parts are written in the order the request names its outputs.
 */
public final class AnswerBook {

    private AnswerBook() {
    }

    /** One output's share of the workbook. */
    public interface Part {

        /** Writes the block from row {@code first} (its header row); returns the last row written. */
        int data(Sheet data, int first);

        /** Writes the section from row {@code first} of {@code Main} (formulas over the block written by {@link #data}); returns the last row. */
        int main(Workbook wb, Sheet main, int first);
    }

    /** Writes the parts; with none, a workbook that says why there is no answer. */
    public static void write(OutputStream out, List<Part> parts, String noAnswer) {
        try (Workbook wb = Workbook.to(out)) {
            Sheet data = wb.sheet("Data");
            if (parts.isEmpty()) {
                data.row(1).text(0, "No data", "header");
                wb.sheet("Main").row(1).text(0, "No answer: " + noAnswer, "normal");
                return;
            }
            int r = 1;
            for (Part p : parts) {
                r = p.data(data, r) + 2;
            }
            Sheet main = wb.sheet("Main");
            int m = 1;
            for (Part p : parts) {
                m = p.main(wb, main, m) + 2;
            }
        }
    }

    /** A zero-based column index as spreadsheet letters (0: A, 25: Z, 26: AA). */
    public static String letters(int index) {
        StringBuilder s = new StringBuilder();
        int i = index + 1;
        while (i > 0) {
            int m = (i - 1) % 26;
            s.insert(0, (char) ('A' + m));
            i = (i - 1) / 26;
        }
        return s.toString();
    }

    /** {@code Data!$C$5:$C$9}: a column's rows of the sheet Data. */
    public static String range(int col, int fromRow, int toRow) {
        String c = letters(col);
        return "Data!$" + c + "$" + fromRow + ":$" + c + "$" + toRow;
    }

    /** {@code Data!$C$5}: one cell of the sheet Data. */
    public static String cell(int col, int row) {
        return "Data!$" + letters(col) + "$" + row;
    }

    /**
     * Names one row of an output (ENGINE_SPEC 8.3 rule 5). With a key, writes a row of its own on Main, after the part's figures (row
     * {@code last + 1}): "Named row", then per key column its name and its value as text ({@link Cell#keyText} of the value given), and defines
     * {@code KEY_<OUTPUT>_<K>} on each value cell; an output without a key has one row and no such row is written. Defines
     * {@code OUT_<OUTPUT>_<COLUMN>} on each of {@code figures} (measure column to the absolute cell of Main that computes it, "$B$12").
     * The names are built by {@link Cell} only. Returns the last row the part has written.
     */
    public static int named(Workbook wb, Sheet main, int last, String output, Map<String, ?> key, Map<String, String> figures) {
        int row = last;
        if (!key.isEmpty()) {
            row++;
            Sheet s = main.row(row).text(0, "Named row " + output, "normal");
            int col = 1;
            for (Map.Entry<String, ?> k : key.entrySet()) {
                s.text(col++, k.getKey(), "normal");
                s.text(col, Cell.keyText(k.getValue()), "normal");
                wb.name(Cell.keyName(output, k.getKey()), main.name(), "$" + letters(col) + "$" + row);
                col++;
            }
        }
        for (Map.Entry<String, String> f : figures.entrySet()) {
            wb.name(Cell.outName(output, f.getKey()), main.name(), f.getValue());
        }
        return row;
    }

    /** The key of row {@code row} of a table, by the key columns of its schema (the answer row a part names). */
    public static Map<String, Object> keyOf(Table t, int row) {
        Map<String, Object> key = new LinkedHashMap<>();
        for (String k : t.schema().key()) {
            key.put(k, t.value(k, row));
        }
        return key;
    }
}
