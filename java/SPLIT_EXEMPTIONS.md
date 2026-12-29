<!--
  Drishti Risk · market and counterparty risk as engines.

  Copyright (c) 2026 Ashutosh Sinha <ajsinha@gmail.com>.
  All rights reserved.

  PROPRIETARY AND CONFIDENTIAL.

  This file is the confidential and proprietary property of Ashutosh Sinha.
  Unauthorised copying, use, modification, distribution or disclosure of this
  file, via any medium, is strictly prohibited except with the express prior
  written permission of the copyright holder.

  See the LICENSE file in the root of this repository for the full terms.
-->
# Split exemptions

The Risk code first lived inside the Drishti framework. This page lists what it still carries from that host. **The list only shrinks**: an entry
is deleted when the code no longer needs it, and nothing is added without the owner's word. The move's tools are in `tools/split/`.

| Exemption | Where | Goes when |
|---|---|---|
| Two host types kept in `com.ash.drishtiplatform.risk.hostcompat`, copied unchanged but for the package: `common.Branding` (the playground workbook's product name) and `testkit.FeedFiles` (test support) | `risk-kernel` (`src/main` and `src/test`) | the workbook takes its branding from the request's options; the tests read their own sample files |
| "Names no host": some code and resources still name `drishti.` settings and pack words in text and keys. The guard `NamesNoHostTest` reports the three modules below and does not fail them (`MOVED_UNTIL_K4`) | `risk-kernel`, `risk-market`, `risk-ccr` | every setting is an engine option and the names are gone |
| Tests that read the committed Drishti test data (`data/testdata/market-risk`, `data/testdata/counterparty-risk`), which this repository does not hold | `VarTestDataPrecisionTest`, `HierarchyEquivalenceTest`, `ExposureParityTest`, the FRTB-SA hand-built cases | the tests read a sample day of this repository |
