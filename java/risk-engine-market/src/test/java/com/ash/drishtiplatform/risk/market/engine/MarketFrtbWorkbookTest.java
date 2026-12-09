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

import com.ash.drishtiplatform.api.engine.Answer;
import com.ash.drishtiplatform.api.engine.Explaining;
import com.ash.drishtiplatform.api.engine.Request;
import com.ash.drishtiplatform.api.engine.Table;
import com.ash.drishtiplatform.api.engine.tck.Cases;
import com.ash.drishtiplatform.api.engine.tck.KitHost;
import com.ash.drishtiplatform.api.engine.tck.RachanaEl;
import com.ash.drishtiplatform.risk.kernel.workbook.AnswerBook;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.nio.file.Path;
import org.apache.poi.ss.usermodel.Cell;
import org.apache.poi.ss.usermodel.FormulaEvaluator;
import org.apache.poi.ss.util.AreaReference;
import org.apache.poi.ss.util.CellReference;
import org.apache.poi.xssf.usermodel.XSSFWorkbook;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * The FRTB-SA workbook states the engine's total (i9b): on the day that delivers sensitivities, default-risk and residual-risk rows the
 * workbook's TOTAL, recalculated, equals the engine's total (167,892.19128138 = SBM 115,892.19 + DRC 42,000 + RRAO 10,000) to 1e-9, and
 * the workbook names the row by key ({@code KEY_FRTB_SA_COMPONENT} reads TOTAL) and {@code OUT_FRTB_SA_CHARGE} is that row's charge.
 */
class MarketFrtbWorkbookTest {

    private static final String CASE = "the-charges-read-the-default-and-residual-risk-rows";

    @TempDir
    Path work;

    @Test
    void theWorkbookTotalIsTheEngineTotalAndTheChargeName() throws Exception {
        Cases.Case c = Cases.read(Path.of("../../tck/cases/market-risk"), "market-risk").stream().filter(x -> x.id().equals(CASE)).findFirst().orElseThrow();
        KitHost host = new KitHost(KitHost.of(MarketRiskEngine.class), work, new RachanaEl());
        try (KitHost.Opened o = host.open(c, KitHost.Variation.PLAIN)) {
            Request r = o.request(o.caseVisibility(), c.request().seed());
            Answer answer = host.within(() -> o.session().ask(r, o.control()));
            Table t = answer.tables().get(0);
            int answerTotal = -1;
            for (int i = 0; i < t.rows(); i++) {
                if ("TOTAL".equals(t.value("COMPONENT", i))) {
                    answerTotal = i;
                }
            }
            assertThat(answerTotal).as("the answer has the row COMPONENT = TOTAL").isGreaterThanOrEqualTo(0);
            double engine = ((Number) t.value("CHARGE", answerTotal)).doubleValue();
            assertThat(engine).isEqualTo(167892.19128138013, org.assertj.core.data.Offset.offset(1e-9));
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            host.within(() -> {
                ((Explaining) o.session()).workbook(r, out, o.control());
                return null;
            });
            try (XSSFWorkbook wb = new XSSFWorkbook(new ByteArrayInputStream(out.toByteArray()))) {
                FormulaEvaluator ev = wb.getCreationHelper().createFormulaEvaluator();
                CellReference key = new AreaReference(wb.getName(com.ash.drishtiplatform.api.engine.Cell.keyName("frtb-sa", "COMPONENT")).getRefersToFormula(),
                        wb.getSpreadsheetVersion()).getFirstCell();
                assertThat(wb.getSheet(key.getSheetName()).getRow(key.getRow()).getCell(key.getCol()).getStringCellValue()).as("KEY_FRTB_SA_COMPONENT").isEqualTo("TOTAL");
                CellReference ref = new AreaReference(wb.getName(com.ash.drishtiplatform.api.engine.Cell.outName("frtb-sa", "CHARGE")).getRefersToFormula(),
                        wb.getSpreadsheetVersion()).getFirstCell();
                Cell named = wb.getSheet(ref.getSheetName()).getRow(ref.getRow()).getCell(ref.getCol());
                assertThat(ev.evaluate(named).getNumberValue()).as("OUT_FRTB_SA_CHARGE recalculated").isEqualTo(engine, org.assertj.core.data.Offset.offset(1e-9));
                Cell total = null;
                for (org.apache.poi.ss.usermodel.Row row : wb.getSheet("Main")) {
                    Cell label = row.getCell(0);
                    if (label != null && "TOTAL".equals(label.getStringCellValue())) {
                        total = row.getCell(1);
                    }
                }
                assertThat(total).as("the Main row TOTAL").isNotNull();
                assertThat(ev.evaluate(total).getNumberValue()).as("Main TOTAL recalculated").isEqualTo(engine, org.assertj.core.data.Offset.offset(1e-9));
                assertThat(total.getAddress()).as("the name is on the TOTAL cell").isEqualTo(named.getAddress());
            }
        }
    }
}
