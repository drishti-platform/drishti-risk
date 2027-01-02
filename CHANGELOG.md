<!-- Copyright (c) 2026 Ashutosh Sinha <ajsinha@gmail.com>. All rights reserved. Drishti Risk. Proprietary: see LICENSE. -->
# Changelog

## 0.7.2 (unreleased)

- **Built on the Drishti engine API 1.4.0 and Drishti Lake 0.11.4.** The pins move; the engines' figures, refusals and descriptors are those of 0.7.1.

## 0.7.1 (2027-01-01)

- **Built on the Drishti engine API 1.3.0, Drishti Lake 0.11.3 and Drishti Math 0.4.0.** The pins move; the engines' figures, refusals and descriptors are those of 0.7.0.

## 0.7.0 (2026-12-30)

- **The market-risk engine applies a person's VaR node limits itself.** The engine declares that it reads node grants (capability `grants`) and is
  given each caller's nodes by the server. A limited caller's answer depends on the rows they may see and on nothing else: the figures of a node
  and of its ancestors are the sums of their rows (their own book of their rows), another desk's rows can change, disappear or double without one
  byte of their answer moving, a node with none of their rows is answered as one the date lacks, and the scope lists (`scope-index`, `scope-nodes`,
  `scope-positions`, `scope-position-values`) hold their rows and nodes only, at the whole book's ordinals. Node limits and row rules together are
  the intersection.
- **No count of the rows a person may not see.** `HIDDEN` reads 0 for any caller who does not see every row (node limits or a row rule): the count
  moved with another desk's trades.
- **Single positions and trades follow the level.** Parts that are single positions or trades of a node granted at `aggregate` level are refused in
  fixed words (`ENG-4003`), naming no id and no count; outputs the grants do not cut (official history and backtest, statistics, reports,
  stress windows, sensitivities, FRTB, `basket-var`) are refused to a limited caller in fixed words; such a caller asks `scope-var` of a basket's
  scope instead, over their own rows.
- **The replay, the matured index and the basket limits are cut, not refused.** `scope-backtest` replays the caller's rows of the scope only;
  `scope-matured-index` lists the matured rows they see (at the whole matured book's ordinals); `scope-limits` gives a basket's limit only when
  every member row of the basket, resolved on the whole book, is theirs (a mixed basket or another desk's has no row). Kit cases for each, with
  the other desk's rows changed.
- **`scope-limits` declares the scenario PVs it reads for a limited caller.** The whole book a limited caller's baskets are resolved on is
  built of the P&L vectors or of the scenario PVs, so `scope-limits` lists `scenario-pv` among its optional inputs beside `pnl-vector`; a kit case
  shows a limited caller's basket limits on a PV-fed book.
- **Built on Drishti API 1.2.0** (engine API 0.1.12): a request without grants is refused (`ENG-4001`); the kit's `grants-by-hand` cases.
- **Documentation checked against the code:** what the counterparty engine answers, the Quant packages and the list of what the code still carries from
  its first host are brought up to date.

## 0.6.0 (2026-12-29)

- **The counterparty engine's add-on what-if takes its supervisory scale from the SA-CCR module.** Method `addon` no longer holds a
  table of SA-CCR supervisory factors: each candidate carries `SA_CCR_SCALE` (the supervisory factor × the adjusted notional × |delta|), which
  Drishti Banking asks the SA-CCR module for. A candidate without it is refused (`RSK-3167`), never given a factor. The profile is computed as
  before and gives the same figures, bit for bit, for the same scale.
- **One rule for a VaR row that cannot be used, shared with the server's own route.** `VarRows` in Drishti Quant decides it for the
  market-risk engine and for Drishti Banking's own loader alike: a row with no scenario set, a value that is not a number anywhere in its vector
  (before the VaR window too), no CURRENCY, a currency not written as its code in capitals (`eur` and `" EUR"` are left out now, `eur` was taken
  before), or a currency without supplied scenario FX. Both routes leave out the same rows and give the same figures.
- **Built on Drishti API 1.1.0.** `drishti.engine.version` follows the API the framework ships (1.1.0: a server that reads `engines.python`; the engine
  surface is unchanged, so no engine changes).
- **The first VaR question of a large date is answered sooner.** The market-risk engine builds a date's book a column at a time and on several
  threads, makes its trade and position look-ups only when one is needed, and hands its large answer tables over as whole columns. On a date of
  one million positions the engine's own work for the first answer fell from 18.3 to 7.6 seconds and the memory it uses up on the way by a
  tenth. Every figure, the order of the rows and the kept file are the same, bit for bit.
- **Kept VaR dates can hold their rows in double precision, as a reference.** `vector-tier: mapped-double` keeps a date's position and trade rows
  as float64 in the kept file (twice the disk of `mapped`, whose rows are float32). The file's header says which form it holds, each form is
  kept under its own name, and one is never read as the other. Node and book figures are the same in both forms: their sums are kept in
  float64 either way. Measured on a date of 100,000 positions: the largest relative difference of `mapped` from the reference is 1.5e-7 on
  a scenario P&L, 1.2e-7 on a VaR and 3.9e-8 on an ES, at most 25 cents on any VaR or ES; about one VaR in a thousand of single
  positions shows one dollar more or less once rounded. `mapped` stays the shipped form.
- **A VaR row that cannot be used is left out, counted and named; the date is no longer refused for it.** A row with no key, no trade, no
  set, no vector, a vector of the wrong length, a value that is not a number, no base PV, or a currency without scenario rates is in no
  figure. Every answer says how many rows each scenario set left out and names the first 20 with the reason (`ROWS_LEFT_OUT n: ...`, 0 said
  too), and the kept file keeps them. A date none of whose rows can be used, or with more than 100,000 such rows, is still refused
  (`ENG-3006`).
- **A date's rows are checked as a whole whoever asks, and a limited viewer is told the cause alone.** A trade sent twice (`RSK-3175`) is
  now found over every row of the date, also the rows a viewer may not see. A viewer whose visibility limits the rows gets the code and
  the cause of any refusal of the date's rows, never a row, trade, run or count, and is told only of the rows they may see that were left
  out; the count of failed trades is not said to them.
- Engine descriptor `market-risk` 0.3.0: option value `vector-tier: mapped-double`; the note `ROWS_LEFT_OUT`. Kept images of 0.2.9 are
  not used; each is built again once. Kit cases `headline-mapped-double-by-hand` and `failed-and-currency-by-hand` (a row in a currency
  without rates left out; a date with no usable row refused).

## 0.5.0 (2026-12-20)

- **Fixed: a VaR is never answered from rows that are not one run of the date (i12).** A cancel sent during the day was skipped and the
  cancelled trade stayed in the figure, without a word; a new trade was counted as the morning's. The market-risk engine now reads RUN_KIND,
  BATCH_ID, VALUE_TYPE, GRAIN, SOURCE_SYSTEM, TRADE_IDS and the valuation dates, and refuses a date it cannot answer, so that the host
  answers it by its own route: intraday rows (`RSK-3170`), two runs on one scenario set (`RSK-3171`), PVs valued on two dates or not on the
  business date (`RSK-3172`), a supplied position that covers a trade also sent on its own (`RSK-3173`), a record that contradicts itself or
  one system in two forms (`RSK-3174`), one trade twice (`RSK-3175`). The refusal reads no vector, and later asks of the session read
  nothing. A column the host does not deliver is not checked, and a blank is never a refusal: a table or a sender older than these columns
  is answered as before.
- **Fixed: the scenario set of a date is chosen as Drishti's own route chooses it (i12).** Two normal or two stress sets (`RSK-3176`) and
  a set with no days or with days out of order (`RSK-3177`) are refused; before, the first set was taken. SET_TYPE
  `STRESSED` is a stress set, a set with no SET_TYPE and the stress prefix is never the normal set, and a normal set of another BUSINESS_DATE is ignored.
- **Fixed: stressed figures use the stress set whole (i12).** The market-risk engine applied the scenario window (250 days by default) to
  the stress set too, so a stress set longer than the window lost its oldest days: stressed VaR, ES, 10-day, parametric, contributions and
  the replayed history could be too low. The window is the normal set's. A stress set of at most the window's length had the right
  figures. An image kept from a cut stress set is not used.
- Engine descriptor `market-risk` 0.2.9: nine input columns more. Kept images of 0.2.8 and before are not used; each is built again once.
- **The ccr engine refuses a path row it cannot use (i12).** A vector shorter or longer than the run's PATHS, a value that is not a finite
  number, and a GRID_INDEX that is missing or not a point of the run's grid refuse the date with `RSK-3105`, naming the trade, its netting set,
  what the row has and what is needed. Before, a longer vector was cut, a row without an index was added to the first grid point, and the
  others ended in a bare exception. Clean data gives the same figures.
- **Fixed: parametric expected shortfall in the explain workbook (i12).** Recalculated in a spreadsheet, the figure came out far too high: the
  expected-shortfall factor had its minus sign inside the power. The normal quantile is now stored the way Excel needs it (`_xlfn.`), so Excel
  does not show `#NAME?`. The figures in the answer itself, on screen and through the API, were right.
- **VaR is never answered without a trade whose currency has no scenario rates (i12).** A scenario-PV row in a currency that `fx-scenario`
  does not hold for the set (or with no CURRENCY) refuses the date with `ENG-3006`, naming the row, the trade, its currency and the set.
  Before, the trade was left out of the book without a word. The matured records' book still leaves such a record out.
- **A P&L vector in another currency than USD is converted (i12).** `pnl-vector` rows are in their CURRENCY: each scenario's P&L is
  converted at that scenario's rate and the PV at today's, as Drishti's own loader does. Before, the engine added the values as USD. A
  currency without rates on the set refuses the date with `ENG-3006`.
- **The engines refuse every other vector row they cannot use (i12).** A row without its id, its trade, its scenario set, its vector or its
  BASE_PV, with a vector of another length than the set, or with a value that is not a finite number refuses the date (`ENG-3006`; exposure
  `RSK-3105`), naming the row, the trade, what it has and what is needed. Before, such a trade was left out or summed without a word.
- **Failed trades are counted (i12).** Both engines read `STATUS`: a row its pricer says failed takes its whole trade out of the figures
  (exposure: every grid point of it), and the answer's notes say how many (`FAILED_TRADES n`, 0 too; an answer
  without the note did not count them). Engine descriptors `market-risk` 0.2.8 and
  `ccr` 0.3.1: one input column more, so kept images are built again once.
- **Build plugins (i12).** maven-compiler-plugin 3.16.0, shade 3.6.2.
- **JUnit 6.1.3 (i12).** Jupiter and Platform share one number (6.1.3) in every build; test sources changed only where the compiler or a test said so.

- **Arrow 20.0.0 (i12).** `arrow.version` 19.0.0 to 20.0.0 (one Arrow version across the platform libraries).
- **JavaCPP 1.5.14 and OpenBLAS 0.3.34 (i12).** `javacpp.version` and `openblas.version` follow Drishti Math; classifiers stay linux and windows x86-64.
- **Java 25 (i12).** The build level, the enforcer rule and the compiler plugin move to Java 25 (`[25,26)`, plugin 3.14.1); Java 21 is retired.

**Retired SIMM names removed (Drishti API 1.0, owner 2026-12-17/18).** `RiskCode.SIMM_NOT_INSTALLED` (`RSK-5333`, never raised since
0.4.0) is gone, and `quant.frtb.FactorDictionary.Factor` loses its `simmBucket` component (always null since 0.4.0): a `Factor` is
`(name, riskClass, type, qualifier, curve, underlying, tenor, underlyingTenor, frtbBucket, sourceNames)`. A breaking change for a caller
that builds a `Factor` (Drishti Banking's `FrtbController` reads `simmBucket` for its `/api/v1/risk/risk-factors` answer and must drop
that field when it moves to this Risk).

## 0.4.0 (2026-12-17)

**ISDA SIMM removed (owner decision 2026-12-17).** The `ccr` engine no longer computes SIMM: the outputs `simm`, `simm-total`, `simm-product`, `simm-version`, `simm-charge`, `simm-bucket`, `simm-factor`, `simm-group`, `simm-addon`, `simm-versions` and `simm-index`, the inputs `sensitivity-element`, `risk-factor`, `simm-parameters` and `fx-spot`, the options `simm-product-classes` and `simm-default-product-class` and the SIMM params are gone, with `quant.simm`, the SIMM playground template and engine settings, and the SIMM cases of the kit; the market engine's `risk-factor` input no longer reads `SIMM_BUCKET`; the code RSK-3165 is withdrawn (a what-if the exposure method refuses after the engine's own checks is RSK-3161). Exposure, pre-deal, what-if and FRTB-SA are unchanged. Engine descriptors: `ccr` 0.3.0 (breaking: the outputs, inputs, options and the code RSK-3165 above are gone), `market-risk` 0.2.7 (one input column gone). Retired, kept for compatibility and removed in i12: the error code `RSK-5333` (`RiskCode.SIMM_NOT_INSTALLED`, never raised) and the record component `FactorDictionary.Factor.simmBucket` (always null from the engine). Drishti Banking 1.4.0 requires this version.

## 0.3.0 (2026-12-15)

**Streamed kept-book builds (Drishti i11 V2).** Kept books are built by streaming: the scenario rows go to the host's scratch (engine API 0.1.10, a file beside the image) and never sit on the heap; the image is byte-identical to the one built from rows on the heap (eight golden cases and an end-to-end ask, by SHA-256). The kept build reserves 16 MB plus 1,536 bytes a position instead of the rows times their values; a disk too full for the rows refuses the ask with `ENG-5003` in words. New in the kernel: `RowStore` (and the marker `RowStore.Cuttable`, so a scratch-backed book sums with the same BLAS path as a heap book). A 10,000-trade, 17,000-scenario book (1.36 GB of rows) builds under `-Xmx128m`.

**Drishti Quant (M5 of the Drishti i11 maths migration).** New module `risk-quant` (`com.ash.drishtiplatform.risk:risk-quant`, package `com.ash.drishtiplatform.quant`): the finance formulas of the VaR, exposure, SIMM and FRTB-SA lines moved out of `risk-market` and `risk-ccr` and out of Drishti Banking's copies into one tier that depends on Drishti Math and the JDK only and never prices. Moved with their bodies unchanged (package and import lines, and the visibility of `ExposureMath.mean`, only): `VarMath`, `VarCalc`, `VarLens`, `StressWindows`, `VarWhatIfMath`, `Backtest`, `ParametricVar`, `ExposureMath`, `ExposureWhatIfMath`, `ExposureGrid`, `CsaTerms`, `LimitMeasure`, `TenorBucket`, the SIMM classes, the FRTB-SA classes and `MethodChoices`. Absorbed from Drishti Math: `WeightedVar` and `ParametricForms`. The FRTB parameter files moved with the tier (`quant/frtb/params`). Quant raises its own neutral `QuantException` (a cause and a detail); `risk-kernel`'s `QuantCodes` gives it the DRS- code and the same text as before. `FrtbParams` and `SimmParams` take the YAML reader as a last argument (the host's strict reader) and hash with the JDK; `QuantHashTest` proves the hashes equal the codec's. The market engine declares three functions (`scenario-pnl` mergeable, `var`, `es`) on `MarketSession` (now public). Proof: golden vectors recorded on the unmoved code (`risk-quant/src/test/resources/golden`) replay bit for bit; the refusal texts (DRS-5331, 5333, 5336, 5322) were recorded on the unmoved code too (`quant-refusals*.txt.gz`) and replay through `QuantCodes` in risk-ccr (`QuantRefusalsReplayTest`). `ParametricVarTest` and `ExposureMathTest` moved into the tier. `QuantTierTest` also refuses inline foreign package names and DRS- codes in the tier. No figure changes.

**One BLAS seam (M4 of the Drishti i11 maths migration).** The risk kernel's own copy of the BLAS seam (`kernel.linalg`: `Blas`, `LinearAlgebra`, `JavaBlas`, `NativeBlas`, `GuardedBlas`, `Canary`) is deleted; the kernels, the OpenBLAS binding, the guards, the self-test and the circuit breaker are drishti-math's `ArrayBlas` seam (`math-core` and `math-native-openblas`, one exact pin, property `drishti.math.version`, a local snapshot until the 0.2.0 tag). `kernel.linalg.LinearAlgebraBinding` is the engine's side: the option `linear-algebra: auto | java` binds as before, and its health adapter reports `DEGRADED` from the market-risk engine when `auto` fell back to Java (Java chosen stays `UP`; the figures are the same, the many-scope sums slower). No figure changes: golden vectors of every routine, recorded from the old kernels before they were deleted, pass bit for bit on the Java path and to a relative 1e-12 on OpenBLAS (and are bit-identical to the old OpenBLAS output on the machine they were recorded on). **Drishti Math is the host's (engine API 0.1.4, the fourth family library).** The engine JARs no longer merge drishti-math: each shade excludes `com.ash.drishtiplatform.math` (and `org.bytedeco`, as before), the descriptors of `market-risk` and `ccr` say `api: "0.1.4"` and `platform: { tools: "1.1", math: "0.1" }`, and the host provides one Drishti Math per JVM (one breaker, one canary, one live switch; its version is checked as the tools and Rachana versions are). The engine kit carries Drishti Math and its natives, so `MarketKitIT`, `CcrKitIT` and the recorded tests run as under a host with no exemption; `MarketJarHoldsNoMathIT` and `CcrJarHoldsNoMathIT` prove the JARs hold no class of Drishti Math or `org.bytedeco`. The engine's health is the lifecycle's, `UP`, also while `auto` serves Java (as in i10b): the warning in the log and the note `linear algebra: Java (reason)` say so; the figures are the same, the many-scope sums slower. Call sites: `MultiSums` (`Gemm`, the many-scope sums), `ParametricVar.matrix`, `MarketRiskEngine` (binding, notes, health), `MarketScopes`; all pass `double[]`.

## 0.2.6 (2026-12-12)

**The smoothed tail rule.** VaR gains a second tail rule beside the ranked one: `RankRule.SMOOTHED` smooths exponentially over the 6 tail days ending at the VaR day (decay 0.5 by default, 0.20 to 0.80, refused outside, never clamped), with its components (scale 1) and a two-row backtest. `VarLens` carries the rule per view (`tailDecay`, its own cache key, the calc and the measures through the rule). Additive: the default path is unchanged to the bit, so every figure of 0.2.5 stays. Builds on Drishti API 0.10.0 (engine API contract 0.1.3), Tools 1.2.0 and Lake 0.9.6.

## 0.2.5 (2026-12-11)

No change of behaviour or of any figure. Built on the i10 line: group `com.ash.drishtiplatform.risk`, packages `com.ash.drishtiplatform.risk.*` (was `com.ash.risk`), the engine API, host and kit of Drishti API 0.9.0 (was Drishti Engine 0.1.x), Drishti Tools 1.2.0, Drishti Lake 0.9.5; the engines `market-risk` and `ccr` are 0.2.5. Drishti Banking 1.1.0 requires it.

**Part of Drishti i10a, the structure release (2026-12-11).** The extension API, Drishti AI, the platform engines and Rūpaka are products of their own, the server is carved into capability jars, and every Maven coordinate is `com.ash.drishtiplatform.<product>`. The versions that go together (the index repository's `COMPATIBILITY.md`, row `i10a`):

| Product | Version | Tag |
|---|---|---|
| Drishti (framework) | i10a | `v2.9.11.i_10a` |
| Drishti API | 0.9.0 | `v0.9.0` |
| Drishti AI | 0.9.0 | `v0.9.0` |
| Drishti Platform Engines | 0.2.0 | `v0.2.0` |
| Rachana | 1.7.0 | `v1.7.0` |
| Drishti Elements | 3.8.1 | `v3.8.1` |
| Drishti Lake | 0.9.5 | `v0.9.5` |
| Drishti Tools | 1.2.0 | `v1.2.0` |
| GenUI sample | 1.2.2 | `v1.2.2` |
| Drishti Rūpaka | 0.9.0 | `v0.9.0` |
| Drishti Banking | 1.1.0 | `v1.1.0` |
| Drishti Risk | 0.2.5 | `v0.2.5` |
| Drishti Genomics | 0.1.2 | `v0.1.2` |

Known items of i10a (all products): some Python tools tests that start a JVM are load-sensitive (they pass alone); the Rūpaka standalone host is not in i10a (Rūpaka 0.9.0 is the `rupaka` module);
twelve framework mechanisms are covered only through Banking's tests; the Analytics engine is off by default until measured; the cluster Net tests are parked for Drill B (the final i10).

Upgrade: take the i10a tags with `python clone_all.py --release i10a` and `build_all.py` of the index repository (the install order is Tools, Rachana, Lake, Drishti API, Drishti AI, Drishti Platform Engines, then the framework); the steps are in the framework's [Deployment and QA guide](https://github.com/drishti-platform/drishti/blob/v2.9.11.i_10a/docs/DEPLOYMENT_AND_QA_GUIDE.md) (section 4.1) and, on Windows, [WINDOWS_DEPLOYMENT_i10a.md](https://github.com/drishti-platform/drishti/blob/v2.9.11.i_10a/docs/WINDOWS_DEPLOYMENT_i10a.md).

## 0.2.4 (2026-12-09)

- `market-risk` (2026-12-09, i9f): a second currency book is no longer refused (503 DRS-1022) while an idle first book still sits inside its
  120 s grace. When the budget refuses a book's build, one eviction pass drops idle books ahead of the grace (least recently asked first,
  the opened book included, never the book asked for and never a book an ask in flight reads), then the take is retried; still refused,
  the refusal stands unchanged. The same eviction-and-retry covers the held bytes of a book found in the host's kept image (the return trip
  USD, EUR, USD with two held books over the ceiling). In the mapped tier (the Banking deployment's) an evicted book is mapped again from
  the host's kept image, not rebuilt; in the heap tier a returning book is built again. The check and the drop of an idle book are atomic
  against an ask pinning it, and only books really dropped are counted. Every forced eviction is logged
  (`warn`) and counted. The host's pressure trim keeps its grace and now also spares books in flight. Budgets and heap are unchanged;
  no figure changes.

## 0.2.3 (2026-12-04)

- `market-risk` (2026-12-04, i9c owner decision): the engine refuses a date whose inputs are inconsistent instead of skipping rows. A vector row
  (`scenario-pv` or `pnl-vector`) of a scenario set that is neither the book's set nor a stress set the date declares refuses the ask with
  `ENG-3006` (`REFUSED`), naming both sets ("vectors of the scenario set X beside the date's set Y"), as Drishti's in-tree loader refuses it
  (DRS-5203); the host answers the previous date with a warning. No figure changes for a consistent date.

## 0.2.2 (2026-12-03)

- `market-risk` and `ccr` (2026-12-03, i9c heap gate): three named heap holders bounded, no figure changes. A market-risk session's position
  vectors keep at most 4 MB (was 16 MB; a vector is summed in milliseconds); a book keeps at most 4 MB of whole-position measures
  (`MarketDerived`, was unbounded: 65 MB of `int[]`; past it a position's measures are made again, the same bits); the `ccr` session lets go of
  its date's path rows when its last running ask ends (`CcrDay$PathRows.mtm`, 11.6 MB), read again by the next cut-set ask.

## 0.2.1 (2026-12-02)

- `market-risk` and `ccr` (2026-12-01, i9b kit laws, engine kit 0.1.1): the engines meet the 0.1.1 laws, descriptors and manifests say api 0.1.1.
  (1) Names by key: every workbook part names the answer row its figures belong to by key, `KEY_<OUTPUT>_<KEYCOLUMN>` beside
  `OUT_<OUTPUT>_<COLUMN>`, through `AnswerBook.named` (the one place; names are built by the engine API's `Cell`, `AnswerBook.name` is gone, a
  guard refuses any other source that writes an `OUT_`/`KEY_` literal or defines a name); the generic part names the first row that has a
  figure. (2) Optional inputs declared: `market-risk` `fx-spot` (sensitivity-sum, sensitivity-ladder, frtb-sa, frtb-contributions),
  `default-risk` and `residual-risk` (frtb-sa, frtb-contributions), `desk-pnl` (official-statistics), `var-limit` (node-var, basket-var,
  scope-nodes, scope-limits); `ccr` `netting-set`, `csa` and `collateral-balance` (the 16 outputs that read the collateral), `trade-valuation`
  and `netting-set-trade` (the outputs that show today's MtM), `credit-limit` (counterparty-summary), `fx-spot` (the SIMM outputs): each pair
  is shown to change its output by a hand case. (3) An answer given without a declared optional input says so in a note
  (`answered without <input>: <outputs>`, `Answers.withoutOptional` at the one place each session builds its answer); no figure changed.
  The absence law is no longer skipped in any case (`sensitivity-columns-by-hand`, `today-mtm-from-stored-members-by-hand`). New hand cases:
  `optional-inputs-by-hand` (a CSA that binds, a balance, valuations, a credit limit), `an-element-in-euros-is-converted-at-the-days-mid`
  (market-risk and ccr), `limits-reach-the-nodes-and-the-baskets`, `a-weekday-without-desk-pnl-is-a-holiday`; the stored-members case now
  stores T3 at 6 (the bank's CE differs from the paths' means) and asks the bank's figures.
- `market-risk` (2026-12-01, i9b, frtb name): the `frtb-sa` row that holds SBM + DRC + RRAO is `COMPONENT = TOTAL`, as released in 0.1.0 and
  0.2.0 (an earlier step of this release renamed it `ALL` so that it sorted first, and is reverted: a changed key is a new major). The
  workbook names the row by key (`KEY_FRTB_SA_COMPONENT = TOTAL`; engine kit 0.1.1), so `OUT_FRTB_SA_CHARGE` is the total whatever the
  order of the rows (with default-risk rows delivered the first row was the DRC total, 42,000, while the name pointed at the total,
  167,892.19). `sensitivity-columns-by-hand` asserts the hand-worked figures (SBM 115,892.19, DRC 42,000, RRAO 10,000, total 167,892.19) and
  runs the explain law; `MarketFrtbWorkbookTest` recalculates the workbook to the engine's total to 1e-9.
- `market-risk` (2026-12-01, i9b P2, extras): the nine extra inputs are each read at the first output that needs it (a session asked `period-stats`
  reads `var-history` only), not all nine at the first need of one. The kept rows are counted by what they hold (a row map's table, nodes and
  strings, a string shared by rows once), so `memoryBytes()` follows the heap (40,000 desk rows: 24.3 MB counted, 27.3 MB measured; the flat
  256 bytes a row counted 10.2 MB). Answers unchanged.
- `market-risk` and `ccr` (2026-12-01, i9b item 19 step 6, kit coverage): `MarketKitIT` and `CcrKitIT` pass `gates / coverage` with no
  exclusion. 35 new hand cases for `market-risk` and 34 for `ccr` (tck/cases, expected values worked by hand on tiny inputs, each case's
  `source` saying how): every output, option value and parameter value was asked; every declared input column is read by a case that carries
  it (the descriptors needed no column removed); the three required-input `NOT_FOUND` cases; one refusal case per code. Each engine
  declares its own codes in `META-INF/drishti-engine/<id>.codes.yaml`: `market-risk` RSK-3120, 3122, 3123, 3130, 3140 to 3143; `ccr`
  RSK-3101 to 3106, 3150 to 3152, 3160 to 3166. Three codes could not be reached and are removed with their throw: `market-risk` RSK-3144
  (the host refuses an enumerated parameter first, ENG-3002), `ccr` RSK-3153 (a trade of the book always has its paths read, an absent row
  zero) and RSK-3154 (the what-if's own checks come first). Answers unchanged; three things the cases showed are fixed: `scope-words` and,
  in USD, `scope-limits` are answered without the scenario vectors (the request no longer names them missing: they read the options and the
  limits); the workbook of `node-components` and `basket-var` states the answer's figures under their `OUT_` names (it defined none) and
  the workbook of `frtb-contributions` states the contributions with `OUT_FRTB_CONTRIBUTIONS_CONTRIBUTION`. `MarketKitIT`'s and
  `CcrKitIT`'s comment now says the recorded cases run in the recorded test, not under tck/cases.
- `market-risk` (2026-11-30, i9b S1, I9B_MEMORY_SPEED_REVIEW item 1): a book's memory reservation is what the book holds. The build's
  transient (16 MB + 16 bytes a scenario and row: 140.2 MB at 509 x 15,986) is reserved only while a book is built on the heap and is
  resized to the book's held bytes once built; a book found in the host's kept image reserves only those. A book read from the host's
  kept file counts its skeleton, not its mapped rows (the session's `memoryBytes` too). A build that fails (a cancel, a refusal, an
  error) gives its reservation back; it leaked on a checked failure. Figures unchanged. At 10,000 positions a book held 93.7 MB of the
  budget for the session; now its skeleton (5.5 MB; ten currency and window books 55 MB, where the old reservations refused the ninth).
- `market-risk` and `ccr` (2026-12-01, i9b B3 S2r, heap review items 2, 3 and 9): `Session.trim` gives back the warm position caches when the
  engine's budget asks (trim order: the least recently used first); the position cache is granted by the engine's budget (none is kept
  until the host grants a limit; `VarBook` no longer sizes it from the heap); a session's position caches keep at most 16 MB together
  (the lane server held 232 MB of `double[]` with caches growing into the engine's loan; measured 231 ms summed on each ask, 171 ms with
  the 16 MB cap, 20 contributions asks of 1,000 positions). With the S1 reservation above, a session's memory is what it holds. Answers
  unchanged.
- `market-risk` and `ccr` (2026-11-30, i9b item 19 steps 1 to 5, the engines are contained): no Jackson in the `ccr` JAR (`SimmParams` on
  `StrictYaml`, the exposure hot file removed); server-tier code out of the engines (the process-wide BLAS binding, sharding, `SumPool` and
  `FeedFiles` moved to the kernel's test JAR); no file tier in the engines (hot-file path, spill, mapped open, `FileMaps`, `ChannelIo`
  removed; clocks come from the context; the position cache is per instance); no static state or system property in the native guard
  (the library is the host's); no static arrays and no static branding in the engines. Answers unchanged.
- `market-risk` and `ccr` (2026-12-02, engine kit 0.1.1 deterministic scan): the trim's "asked within the grace" times come from the context's clock, not `System.nanoTime`; a grace of zero trims every book but the opened one. Answers unchanged.
- Pins: engine 0.1.1 (the release; it brings the kit laws above) and Drishti Lake 0.9.3; engine and Lake poms say the released versions.
- Version 0.2.1 (2026-12-02): the fix release after 0.2.0.

## 0.2.0 (2026-11-30)

- `ccr` (2026-11-30, i9a): `scope-resolution` adds `UNKNOWN` (the scope's names the date does not hold) and `NOTES` (how its groups
  read), one a line, so the host's provenance states them on the engine path as in-tree does.
- Version 0.2.0 (2026-11-29, i9a pre-build review F7): 0.1.0 is released (`release/0.1.0`), so the next JARs never reuse its
  name; Drishti's pin follows.
- `market-risk` (2026-11-29, i9a pre-build review F5, F6 and the explain gap): through the stressed lens the parts of `part-by position`
  and `part-by trade` are keyed by the normal set's positions (`POSITION`, `PART_KEYS`: scope-index's, what the host maps), not the stress
  book's, which shift when the stress set lacks a trade. `official-statistics` `SYNTHETIC` counts the asked node's records of the period
  that are synthetic (Drishti's `VarPeriodStats`), never another node's record of the same date. The explain contract now covers the
  scope outputs (`scope-var`, `scope-path`, `scope-backtest`, `scope-contributions`, `scope-pcomponents`, `scope-pvar`,
  `scope-correlation`), a node output of a basket's own tree or with matured items, `node-pvar` through a lens, and `official-history`
  and `official-statistics`: a VaR or ES (or HVAR) ranked from the vector it was measured on (through the lens), PVaR and PES from the
  row's fit, every other cell one stated step (a stored record, a period statistic, a contribution) naming its workbook cell; the workbook
  recomputes the ranked figures with `-SMALL` over the vectors. `node-var-horizon`'s workbook names point at the answer's first row (the
  least NODE_ID), not the book's first node. Kit cases: the stress set without a trade (`scope-lens-by-hand`), the asked node's synthetic
  records (`synthetic-history-by-hand`); 31 explain skips removed (the two synthetic-history skips are removed too: both cases pass explain).
- `ccr` kit case `today-mtm-from-stored-members-by-hand` runs every law but absence (was `laws: []`), the skip's reason stated.
- `market-risk` (2026-11-29, i9a C20, the engine asks of the refusal sweep): `scope-path` takes parts (`parts` and `part-nodes`, or
  `part-by` position or trade with `top`) and answers the part that lost most on each scenario (`FROM`, the first part on a tie;
  `FROM_PNL`; `PART_KEYS` with part-by), Drishti's ranked table's `from` for an expression, a list, a leaf's largest positions or a
  position's trades. `scope-contributions` `part-by trade` (each row of the set a part, `POSITION` and the new `TRADE`; `top` with the
  REST row and the totals over every part, as for positions). The `var-history` input's optional `CURRENCY` (absent: USD) keeps each
  currency's official records apart; `official-history` and `official-backtest` take `currency`, every other output reads the USD
  records. `official-statistics` takes `average-days` and `stress-weeks` (0: the settings), echoed in `AVERAGE_N_DAYS` and
  `STRESS_WEEKS`. A label with an apostrophe in a flow mapping (backtest-days `SYNTHETIC`) made the descriptor unreadable: quoted.
  Kit cases `c20-asks-by-hand`.
- `market-risk` (2026-11-29, i9a gaps C4 and C9, engine halves): `scope-scenarios` names the set its days are of on every row
  (`SCENARIO_SET`, never a window's label; `DESCRIPTION`; `SYNTHETIC`), read from the new optional `scenario-set` columns `DESCRIPTION`
  and `SYNTHETIC` (a true flag or the text true in any case), so a host says Drishti's `lens.stressSet` (id, days, description,
  synthetic) from the one ask it already makes for the days. A what-if on a row set (`rows`, any scope that is not a node) is explained
  and given its workbook part on that row set (before, both read the root node's vector); the answer, its explanations and its workbook
  share one computation per request. Kit cases `stress-set-by-hand` (the stress set's and a window's days, a what-if in EUR on a row set).
- `ccr` (2026-11-29, i9a gaps C12, C15 and the scope's horizon): `exposure-profile` takes `dates` (primary, the default, or all): with
  all it answers every grid date of the run (Drishti's `dates=all`; `POINT` then the grid index), a look-back point with its
  uncollateralised EE only (each netting set's mean of max(V, 0), a cut set its scope trades' paths summed), its tenor and other figures
  null (EE, ENE, EEE and PFE now nullable). `exposure-summary` gains `HORIZON_YEARS`, min(1, the scope's longest life), the span EPE and
  EEPE average over (Drishti's `horizonYears`); the recorder's cases carry it (computed from the recorded trades' maturities). New output
  `exposure-contributions-trades`: by trade, each trade part's columns as the run holds them (netting set, product, desk, book, asset
  class, notional, maturity, today's MtM), in the contributions' order (Drishti's trade rows of the contributions). Hand case
  `profile-all-and-trade-columns-by-hand`. Contributions `alone` and `profile` (C13) were already answered (E2).
- `ccr` (2026-11-29, i9a integration): today's MtM on a date without trade valuations is each netting set's stored members' MtM (new
  optional input `netting-set-trade`, the TRADES child rows of `risk/netting-set@1`), as Drishti's loader reads it; before, the paths'
  mean at the first grid date stood in, so CE and EEPE differed from in-tree on the 10,000-trade lake (hand case
  `today-mtm-from-stored-members-by-hand`). Each book's netting-set collateral views are computed once a book, not on every netting
  set's scope ask.

## 0.1.0

- Known at release (2026-11-29; fixed in the next release): the kit's scan of `drishti-risk-market-0.1.0.jar` reports two findings the release
  build does not gate on (`MarketKitIT` skipped; `MarketRecordedIT` and `CcrRecordedIT`, the recorded bit-for-bit runs, pass): `delivery / links
  closed` (`org.bytedeco.javacpp.tools.Slf4jLogger`, referenced from `org.bytedeco.javacpp.tools.Logger`, resolves nowhere) and `scan / closed`
  (72 findings in the hostcompat classes: reflection by name, mutable static state, threads that are not the host's). The JAR's answers are unchanged.
- `market-risk`, kit (2026-11-28, Drishti lane S2b): the workbooks use only the functions Excel, LibreOffice and Google Sheets share and
  whole ranges (expected shortfall as the sum of the k smallest by `SMALL`, k by `ROUNDUP`, `NORM.S.INV`, the normal density by `EXP` and
  `PI`, variances and covariances from `SUMPRODUCT` of ranges, gross sensitivity by `SUMIF`); the node-pvar names point at the answer's
  first row (key order); the period statistics' high and low formulas read `$.rows[*].VALUE`; the outputs that read vectors declare
  `needs-any: [ pnl-vector, scenario-pv ]`; the window parameter takes the word `all` (0). The summation runs on the host's executor
  (`ParallelSums(executor, ..)`; `SumPool` for code outside a host); the engine's linear algebra is Java (an engine loads no native
  library: the option `linear-algebra` removed, it changed nothing); the FRTB parameters read with the platform's `StrictYaml` (no
  Jackson in risk-kernel or risk-market main; risk-kernel's unused Arrow, SLF4J and Jackson dependencies removed). Three hand cases
  corrected to the outputs' key order (node-var-horizon, sensitivity-ladder, what-if) and the what-if factor given as a number.
  The kit's scan: 338 findings to 58.
- `market-risk`, R2 speed (2026-11-28, Drishti lane S2; R2 engine speed design steps 2, 5, 8, 9): `descriptor()` read once per engine
  object; the planner looks only at the books a set touches; each node's and whole position's measures and each visibility's rows kept
  with the built book as session state (`MarketDerived`); a scope's parts summed as Drishti's in-tree parts (a node whole its aggregate, a
  position whole its row). The date opens with its small inputs only; the vector inputs are read in one pass straight into the book
  (`MarketRows`), nothing delivered kept; the extras read at the first output that needs them. On the mapped tier each book lives in the
  host's kept image (`MarketImage`: the hot layout of `VarHotFile` written through the host's `ImageWriter` and read back in place), so a
  restart or a second session maps it; option `zero-copy` and `HostRows` removed (the image replaces them). The open names its stage
  (`Control.progress`: "reading 62,000 of 100,000 rows") for a host that shows "preparing". Kit case `headline-mapped-by-hand`.
- `ccr`: the rest of Drishti's SIMM on the engine: params `simm-overrides` (key=value parameter what-ifs, as the workbook's Config tab
  names them: never the regulatory figure), `simm-addon-fixed`, `simm-addon-multipliers`, `simm-addon-factors`, `simm-addon-lines` (the
  CSA's add-on terms and the scope's notional lines, the host's; each notional converted by `fx-spot`); `simm-scope: EXAMPLE` runs the
  hand-built examples (no data read); new outputs `simm-charge`, `simm-bucket`, `simm-factor`, `simm-group`, `simm-addon` (the
  explanation's steps: charges, buckets with K and S, weighted sensitivities, concentration groups, add-on lines) and `simm-versions`
  (every version of `simm-parameters`, installed or refused with why). A refused override or add-on term is RSK-3164/RSK-3165 in the
  method's words. R2 SIMM leftovers.
- `ccr`: SIMM for a host-resolved scope: new param `simm-members` (SCOPE, SENSITIVITY_ID: a netting set's records as the host's trade
  master places them, an analytic scope's records; each scope its records' elements in the input's order, one trade per record, as
  Drishti's in-tree run builds it; `simm-scope` is then not read) on `simm` and `simm-total`; new outputs `simm-product` (each scope's SIMM
  of a product class) and `simm-version` (the run's parameter file: version, effective date, SHA-256, thresholds currency, the regimes it
  recognises, its description). Drishti's `GET /api/v1/risk/simm` on the engine path reads them, every SIMM input a lake table. R2 SIMM.
- `ccr`: `exposure-tree` adds `ORDER` (the nodes in the engine's order: the netting sets in the book's order first), so a host reading
  only its reference data takes the netting sets' order from the engine (Drishti's engine-path tree without the in-tree paths). R2 exposure part 3.
- `ccr`: new outputs `exposure-official` and `exposure-official-profile` (the figures of Drishti's official exposure record for the scopes
  the host names, param `scopes`, with `scope-members` for a scope only the host resolves, a hierarchy node's trades, never standalone:
  netting sets, partial sets, trades, CE, EPE, EEPE, peak EE, peak PFE at 95% and 99% and its date, flags,
  the profile; a scope the book cannot answer is a row with its note), `exposure-trade-ee` (every trade's EE contribution at every primary
  point, the record's audit) and `exposure-by-netting-set` (a scope's netting sets with their own figures and their part of the scope's
  peak PFE, Drishti's captures); kit cases for each. R2 exposure part 3.
- `ccr`: new outputs `exposure-what-if` and `exposure-what-if-profile` (Drishti's `POST /what-if`: method `paths`, each candidate's
  MtM on every path, a booked trade's copy scaled or supplied, added to its netting set path by path by the moved `ExposureWhatIfMath`;
  method `addon`, the conservative proxy on the scope's own profile; rows BEFORE, AFTER and ITEM:<id>; params `method`, `candidates`); new
  param `groups` (each connected group's member counterparties from the host's reference) so `GROUP:<id>` scopes resolve by Drishti's scope
  words. Kit: `tck/cases/ccr/exposure-outputs-by-hand.yaml` (tree, tree EE, run, flags, a group's resolution, summary and profile,
  distribution, histogram, fan, contributions, both what-if methods, netting-set and counterparty summaries); every answered measure has
  its workbook name (the figures part), an explanation keyed by every key column, and the pre-deal buckets' peaks as `MAX` over their
  consecutive rows (the kit's explain and workbook laws now pass for every ccr case). R2 exposure part 3.
- `ccr`: new outputs `exposure-tree` (every netting set with paths, every counterparty, the bank and every legal entity the request
  sees, each evaluated as `exposure-summary` evaluates its scope: netting sets, trades, EPE, peak EE, peak PFE and its tenor, flags; a
  note instead when an interactive answer cannot sum it), `exposure-tree-ee` (each node's EE at every primary point), `exposure-run`
  (the run's id, paths, grid and primary dates) and `exposure-flags` (a scope's netting sets and flags), for Drishti's exposure tree,
  its netting-set pages and the contributions route's audit line on the engine path (R2).
- `ccr`: new outputs `exposure-distribution` (a scope's exposure across the paths at a primary point `at`, -1 the peak PFE's: mean,
  share without exposure, paths, range), `exposure-histogram` (param `bins`) and `exposure-fan` (quantiles 5 to 99% at every primary
  point), for Drishti's `/scope/distribution` on the engine path (R2).
- `ccr`: new outputs `exposure-contributions` (a scope's parts by netting set, counterparty, legal entity, trade or asset and each part's
  contribution to EE, EPE or PFE, its share and incremental PFE, in the calculation's order `RANK`; params `by`, `figure`, `at`) and
  `scope-resolution` (a scope's canonical text, kind, id and trades), for Drishti's `/scope/contributions` on the engine path (R2).
- `ccr`: `counterparty-summary` adds `LIMIT_ID` and `LIMIT`, the counterparty's stored credit limit as the pre-deal check reads it
  (`credit-limit`, the first by id; empty without one), so a host's exposure Home joins nothing itself (R2, Drishti's role Homes).
- `ccr` (R2 MC-12, exposure): option `vector-tier` (`heap`, the default: float64 netting-set matrices; `mapped`: every value, exposure and
  negative-exposure row float32, rounded once and read into float64 sums in row order, as a host's mapped exposure tier's hot file keeps
  them; half the bytes). `ExposureParityTest.aHeapBookOfFloat32RowsEqualsTheHotFileToTheBit`: every netting set, the counterparty, the
  bank, a desk cut and a standalone trade under each collateral model, every figure and profile point to the bit.
- `market-risk` (R2 MC-12): option `vector-tier` (`heap`, the default: float64 rows as delivered; `mapped`: the rows as a host's mapped
  VaR tier keeps them). On `mapped` each book (USD, and each book converted from it) keeps every position as one float32 row, the
  float64 sum of its trades converted once, and the trades of positions of several trades as float32 rows, in the hot file's layout
  (`MappedMatrix.held`, `VarBook.withFloat32Rows`), read through the same `GroupedVectors` in the same reduction order; the node and book
  aggregates stay float64. Drishti sets it from its tier (`drishti.var.tier.mode`), so row-set figures, position parts and every other
  currency are the in-tree route's raw bits on the mapped tier too. `VarHotFileTest`: a heap book with float32 rows equals a hot file's
  book to the bit (every position, trade, scope, random set and node, 1 and 4 threads).
- `market-risk` (R2 lane G, part 4): `official-history` and `official-backtest` over `var-history`: a node's official records to the
  session's date (the latest result version of each date at the engine's confidence, the newest `days`), each record's VaR, ES and
  hypothetical P&L as stored, and their backtest (each day's hypothetical P&L against the record before: days, exceptions, the scaled
  Basel light, Kupiec's and Christoffersen's tests within relative 1e-12): Drishti's history of a node with official records. The
  inputs' needs are a `Map.ofEntries` (more than ten outputs need extras). `official-statistics`: a node's period statistics with what a
  host shows beside them (each point's date, result version and capture id: `var-history` now reads `CAPTURE_ID`; the weekdays without a
  record as dates, a weekday without desk P&L a holiday; the VaR and stressed VaR averages with the records they take, summed in the
  host's order): Drishti's `GET /statistics` on the engine path, every number to the bit. `node-pvar-components` also gives the moments
  each component is made of (`SIGMA`, `MU`, `COV`): Drishti's contributions' parametric columns on the engine path. `node-pvar` takes
  `stressed`, `horizon` and `ten-day-method`: each node's fit through that lens (the lens's own vectors on the normal or the stress set;
  `HVAR` and `K` the lens's), Drishti's parametric block through a horizon or the stress set; its cells through a lens are not explained
  and have no workbook part yet (refused in words). `scope-pmatrix`: the parts' parametric covariance and correlation (row sets in the
  host's order, each summed as `scope-var` sums it; one `dgemm` through the bound linear algebra, named): Drishti's contributions'
  `matrix=true` on the engine path.
- `market-risk` (R2 lane G, part 3): `scope-backtest`, the replayed history of a row set (the newest `days` scenario P&Ls, summed as
  `scope-var` sums the rows, against the set's VaR of the date, each day tested against the VaR before it by `Backtest`: days,
  exceptions, the zone with Basel's limits scaled under 250 days, Kupiec's and Christoffersen's tests; in-sample): Drishti's history of
  a scope without official records, to the in-tree route's figures (likelihood ratios within relative 1e-12).
- `market-risk` (R2 lane G, part 3): `node-pvar` carries what a host's parametric block shows: the fit's shape and the ES quantile (`SKEW`,
  `EXCESS_KURTOSIS`, `Z_ES`, `ES_FACTOR`), the historical rank `K`, the `SCENARIO_SET` and its `LAST_DAY` (the hand case extended by hand). Convert first (Drishti owner decision 2026-11-27): `scope-var`
  and every row-set output sum the book converted to the reporting currency (no per-currency totals), so a node whole is `node-var`'s
  figure to the bit in every currency.
- `market-risk` (R2 lane G, part 2): `scope-contributions` (the parts of a row set, each a row set summed as `scope-var` sums it, with
  standalone VaR and ES, component VaR and ES, share and incremental VaR: Drishti's tree contributions and headline parts to the bit in
  USD), and `what-if` takes `rows` (any scope the host resolved: the before is the row set's summed P&L, not only a node's aggregate).
- `market-risk` (R2 lane G): `scope-path` (a row set's P&L path: the summed scenario P&L, the scenarios worst first in the
  measures' own order, the VaR rank, the ES count and a histogram of `bins` equal bins; VaR and ES are `scope-var`'s to the bit) and
  `scope-scenarios` (the window's scenario dates, what a PNL index means). The descriptor parses again: a flow-mapping label of
  `scope-correlation` held an apostrophe, so `market-risk` was "not installed" in a host (the JAR of `264b8ff` never started).
- `market-risk`: `scope-limits` and `basket-var` take `currency` (the USD limit over the currency's base rate, as a converted book holds
  its nodes' limits and as Drishti's headline route converts it: Drishti owner decision 2026-11-27, convert first; the six EUR cases of
  `tck/recorded/market-risk` re-recorded in `basket-var`'s LIMIT and LIMIT_USE only, 336 cells; every other recorded bit unchanged), and
  `scope-position-values` gives the positions' amounts in the reporting currency (a rule over an amount selects as Drishti's in-tree
  route does in that currency).
- `ccr` (R2, Drishti's exposure routes on the engine): `exposure-summary` and `exposure-profile` take the measure parameters
  `confidence` (the PFE confidence; 0: the engine's `pfe-confidence`) and `collateral` (lagged, current or none, the uncollateralised view;
  empty: the engine's `model`), as Drishti's `q` and `collateral`; the book is the same, only the measures read it differently. A new
  output `counterparty-summary` gives every counterparty's figures (the counterparty grain of the Exposure Home: netting sets, trades, CE,
  EPE, EEPE, peak EE, peak PFE and its date), each as `exposure-summary` of `CPTY:<id>`; credit limits stay the host's to join. The
  pre-deal check reads a netting set summed whole from the book's matrices as the set alone (its exposure and negative matrices), as
  Drishti's what-if does: the kit's three pre-deal cases that failed with a null matrix give their worked answers.
- The engines' remaining outputs (R1, branch `r1/outputs`), each with its descriptor entries, explanation and workbook part:
  `market-risk` adds `node-pvar` and `node-pvar-components` (parametric VaR, equal or EWMA), `node-var-horizon` (stressed set, 10-day by
  the square root of 10 or overlapping sums), `stress-window` (from `pnl-history`), `backtest` and `backtest-days` (official records of
  earlier dates against `desk-pnl`: zone, multiplier, Kupiec, Christoffersen), `period-stats` and `regulatory-report` (from
  `var-history` and `report-row`), `sensitivity-sum` and `sensitivity-ladder` (the MR cube's sums and ladder), `frtb-sa` and
  `frtb-contributions` (SBM by class, measure and bucket in three scenarios, DRC, RRAO, with the Basel parameter files now in the JAR)
  and `what-if` (supplied vectors in a `table` parameter); `ccr` adds `netting-set-collateral`, `pre-deal` and `pre-deal-buckets` (the exact
  method against `credit-limit` and its tenor buckets: approve, refer, decline; EAD = alpha x EEPE) and `simm` and `simm-total` (ISDA SIMM
  under the bank's parameter file delivered as `simm-parameters`). An output that lacks an input it needs is not found by name while
  the others are answered. The kernel gains `InputRows` (one way to read an input into rows) and `AnswerBook` (one workbook made of a part
  per output). Shared pieces moved out of the services into the calc packages: `Periods`, `FrtbScope`, `TenorBucket`, `LimitMeasure`.
- Kit cases: `tck/cases/market-risk/outputs-by-hand.yaml` (11 cases) and `tck/cases/ccr/pre-deal-by-hand.yaml` (6 cases), worked by
  hand in IEEE doubles in the moved classes' order of operations; `tck/recorded/market-risk/drishti-frtb-hand-built.yaml` (5) and
  `tck/recorded/ccr/drishti-simm-hand-built.yaml` (4, with the toy SIMM file) harvested from FrtbHandBuiltCasesTest and
  SimmHandBuiltCasesTest, to the cent.
- Host types removed (K4, K6 where nothing needed them): `DrishtiException` and `ErrorCode` (now the kernel's `RiskFailure` with a
  `RiskCode`), `Principal` (the kernel's `Caller`), `ModuleHomes`, Spring's four stand-ins, `EngineWide`, `EngineOffException`, `Work`,
  `BusyRefusal`, `JvmTempDir`, `ModuleLoaders`; `SPLIT_EXEMPTIONS.md` shrinks accordingly.
- The repository (design step K1): reactor, BOM, guards, launchers, README, LICENSE.
- `risk-api` skeleton against engine-api 0.1 (design 4.1, 4.2 as amended by ENGINE_INTEGRATION_DESIGN 9.2): the facade, the module SPI,
  the contract names, `RiskException`. Answers, explanations, tables and partials are the engine API's types.
- The move (design K3, milestone R1): market risk and CCR from Drishti's frozen G4 head `3813b8735`, with history (308 commits) by
  `git filter-repo` over `tools/split/paths.txt`; 294 files, 52,473 main and 13,227 test lines of Java; packages renamed in one commit
  to `com.ash.drishtiplatform.risk.kernel`, `com.ash.drishtiplatform.risk.market`, `com.ash.drishtiplatform.risk.ccr`; 56 host types parked in `com.ash.drishtiplatform.risk.hostcompat`; every
  exemption, and the step that removes it, in `java/SPLIT_EXEMPTIONS.md`.
- Lines of business isolated (owner, 2026-11-22): `risk-market` + `risk-engine-market`, `risk-ccr` + `risk-engine-ccr`, placeholders for
  liquidity and climate; `LineOfBusinessIsolationTest`.
- The engines: `market-risk` (product `drishti-risk-market`) and `ccr` (product `drishti-risk-ccr`), each its own merged JAR, with the
  five lifecycle methods, `health()` and `stats()`.
- The reference recorder (`tools/split/recorder`): `harvest_goldens.py` keeps Drishti's goldens as expected values now
  (`tck/recorded`); `RiskRecorder.java` runs Drishti's own classes over its test data to write the bit-exact kit cases and the inputs.
