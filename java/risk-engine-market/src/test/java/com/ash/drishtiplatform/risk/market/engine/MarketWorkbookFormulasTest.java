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

import static org.assertj.core.api.Assertions.assertThat;

import com.ash.drishtiplatform.api.engine.Explaining;
import com.ash.drishtiplatform.api.engine.Request;
import com.ash.drishtiplatform.api.engine.tck.Cases;
import com.ash.drishtiplatform.api.engine.tck.KitHost;
import com.ash.drishtiplatform.api.engine.tck.RachanaEl;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.apache.poi.ss.usermodel.Cell;
import org.apache.poi.ss.usermodel.CellType;
import org.apache.poi.ss.usermodel.Row;
import org.apache.poi.ss.usermodel.Sheet;
import org.apache.poi.xssf.usermodel.XSSFWorkbook;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * The text of every formula the hand cases' workbooks hold, read as a spreadsheet reads it, whatever library recalculates them here.
 * A minus sign binds tighter than {@code ^} there: {@code -A1^2} is (-A1)^2, so a minus before a power needs brackets, {@code -(A1^2)}. A function newer than Excel 2007
 * is stored with the prefix {@code _xlfn.}; without it Excel shows {@code #NAME?}. The workbooks of the parametric cases are left in {@code target/workbooks}.
 */
class MarketWorkbookFormulasTest {

    /** A function with a dot in its name (NORM.S.INV, STDEV.S ...) came with Excel 2010 or later. */
    private static final Pattern DOTTED = Pattern.compile("(?<![A-Za-z0-9_.])([A-Z][A-Z0-9]*(?:\\.[A-Z0-9]+)+)\\(");

    @TempDir
    Path work;

    @Test
    void aMinusBeforeAPowerIsFoundInEveryForm() {
        assertThat(List.of("EXP(-A1^2/2)", "-A1^2", "EXP(-NORM.S.INV(0.975)^2/2)", "2*-(A1+B1)^2", "1=-Main!$B$4^2", "IF(A1,-f(g(1),\"a)b\")^2,0)", "- A1 ^ 2", "--A1^2"))
                .allMatch(MarketWorkbookFormulasTest::minusBeforePower);
        assertThat(List.of("EXP(-(A1^2)/2)", "B1-A1^2", "(A1)-B1^2", "2-3^2", "A1^-2", "-A1*B1^2", "-(D5-L5*G5)", "f(1)-g(2)^2", "\"-A1^2\"", "A1%-B1^2"))
                .noneMatch(MarketWorkbookFormulasTest::minusBeforePower);
    }

    @Test
    void theFormulasOfEveryHandCaseReadTheSameInEverySpreadsheet() throws Exception {
        List<String> bad = new ArrayList<>();
        int books = 0;
        int formulas = 0;
        int parametric = 0;
        Path kept = Path.of("target/workbooks");
        Files.createDirectories(kept);
        for (Cases.Case c : Cases.read(Path.of("../../tck/cases/market-risk"), "market-risk")) {
            byte[] book = workbook(c);
            if (book == null) {
                continue;
            }
            books++;
            boolean normal = false;
            try (XSSFWorkbook wb = new XSSFWorkbook(new ByteArrayInputStream(book))) {
                for (Sheet s : wb) {
                    for (Row row : s) {
                        for (Cell cell : row) {
                            if (cell.getCellType() != CellType.FORMULA) {
                                continue;
                            }
                            formulas++;
                            String f = cell.getCellFormula();
                            normal |= f.contains("NORM.S.INV");
                            Matcher m = DOTTED.matcher(f);
                            if (minusBeforePower(f) || m.find()) {
                                bad.add(c.id() + " " + s.getSheetName() + "!" + cell.getAddress() + ": " + f);
                            }
                        }
                    }
                }
            }
            if (normal) {
                parametric++;
                Files.write(kept.resolve(c.id() + ".xlsx"), book);
            }
        }
        assertThat(bad).isEmpty();
        assertThat(books).as("workbooks read").isGreaterThanOrEqualTo(10);
        assertThat(formulas).isPositive();
        assertThat(parametric).as("workbooks with the normal quantile").isGreaterThanOrEqualTo(3);
    }

    /** The case's workbook, or null when the case has none (it is refused, or leaves the law explain out). */
    private byte[] workbook(Cases.Case c) throws Exception {
        if (!c.laws().runs("explain")) {
            return null;
        }
        KitHost host = new KitHost(KitHost.of(MarketRiskEngine.class), work.resolve(c.id()), new RachanaEl());
        try (KitHost.Opened o = host.open(c, KitHost.Variation.PLAIN)) {
            if (!c.changes().isEmpty() && o.apply(c.changes()) != null) {
                return null;
            }
            Request r = o.request(o.caseVisibility(), c.request().seed());
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            host.within(() -> {
                ((Explaining) o.session()).workbook(r, out, o.control());
                return null;
            });
            return out.toByteArray();
        } catch (com.ash.drishtiplatform.api.engine.EngineException refused) {
            return null;
        }
    }

    /** True when a minus sign that is a sign, not a subtraction, stands before something raised with {@code ^}. */
    static boolean minusBeforePower(String formula) {
        String f = formula.replaceAll("\"[^\"]*\"", "\"\"").replaceAll("\\s+", "");
        for (int i = 0; i < f.length(); i++) {
            if (f.charAt(i) == '-' && (i == 0 || "(,;+-*/^&=<>{".indexOf(f.charAt(i - 1)) >= 0)) {
                int end = operandEnd(f, i + 1);
                if (end < f.length() && f.charAt(end) == '^') {
                    return true;
                }
            }
        }
        return false;
    }

    /** The end of the operand that starts at {@code at}: further signs, a name, number, reference or quoted sheet, and the brackets that follow. */
    private static int operandEnd(String f, int at) {
        int i = at;
        while (i < f.length() && (f.charAt(i) == '-' || f.charAt(i) == '+')) {
            i++;
        }
        while (i < f.length()) {
            char ch = f.charAt(i);
            if (ch == '(') {
                int depth = 0;
                do {
                    depth += f.charAt(i) == '(' ? 1 : f.charAt(i) == ')' ? -1 : 0;
                    i++;
                } while (i < f.length() && depth > 0);
                return i;
            }
            if (ch == '\'') {
                int close = f.indexOf('\'', i + 1);
                i = close < 0 ? f.length() : close + 1;
            } else if (Character.isLetterOrDigit(ch) || "._$!:\"".indexOf(ch) >= 0) {
                i++;
            } else {
                return i;
            }
        }
        return i;
    }
}
