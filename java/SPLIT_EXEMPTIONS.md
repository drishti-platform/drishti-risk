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

What the move (step K3 of the Drishti Risk design) left that the product's rules forbid, each with the step that removes it. **This
list only shrinks**: a step that removes an entry deletes its row; nothing is added after K3 without the owner's word.

The move: `git filter-repo` on a fresh clone of Drishti at the frozen G4 head `3813b8735` (`origin/wip/g4-rehearsal-rx`), over the
allow-list `tools/split/paths.txt` (made by `tools/split/allow.py`, each file's earlier names followed through Drishti's renames),
merged with `--allow-unrelated-histories`; then one commit renaming the packages (`tools/split/rename.py`) and parking the host types
(`tools/split/hostcompat.py`). Drishti itself was not changed.

## 1. Host types parked whole in `com.ash.drishtiplatform.risk.hostcompat` (risk-kernel)

Copied unchanged but for the package; each is removed when the step named retires the code that uses it. Removed so far (R1, branch
`r1/outputs`): `DrishtiException` and `ErrorCode` (the moved code throws the kernel's `RiskFailure` with a `RiskCode`, `RSK-` and Drishti's
number), `Principal` (the kernel's `Caller`: an actor for the audit line and the visibility signature), `ModuleHomes` (the FRTB parameters are
the product's own resources unless an absolute folder is given), Spring's four stand-ins (the properties records are the values a host binds
as options), `EngineWide` (a comment on the two static fields K6 removes), `EngineOffException` (`RiskFailure` with `ENGINE_OFF`; the switch is
the host's), `Work`, `BusyRefusal`, `JvmTempDir` and `ModuleLoaders` (nothing named them).

| Parked type | Drishti's type | Removed at |
|---|---|---|
| `com.ash.drishtiplatform.risk.hostcompat.api.AsOf` | `com.ash.drishtiplatform.api.AsOf` | K5 |
| `com.ash.drishtiplatform.risk.hostcompat.api.ColumnSet` | `com.ash.drishtiplatform.api.ColumnSet` | K5 |
| `com.ash.drishtiplatform.risk.hostcompat.api.DataNode` | `com.ash.drishtiplatform.api.DataNode` | K5 |
| `com.ash.drishtiplatform.risk.hostcompat.api.DatesInUse` | `com.ash.drishtiplatform.framework.common.support.DatesInUse` | K5 |
| `com.ash.drishtiplatform.risk.hostcompat.api.EntityDocument` | `com.ash.drishtiplatform.api.EntityDocument` | K5 |
| `com.ash.drishtiplatform.risk.hostcompat.api.EntityRef` | `com.ash.drishtiplatform.api.EntityRef` | K5 |
| `com.ash.drishtiplatform.risk.hostcompat.api.KeyRange` | `com.ash.drishtiplatform.api.KeyRange` | K8 |
| `com.ash.drishtiplatform.risk.hostcompat.api.NodeType` | `com.ash.drishtiplatform.api.NodeType` | K5 |
| `com.ash.drishtiplatform.risk.hostcompat.api.PathWalker` | `com.ash.drishtiplatform.api.PathWalker` | K5 |
| `com.ash.drishtiplatform.risk.hostcompat.api.Provenance` | `com.ash.drishtiplatform.api.Provenance` | K5 |
| `com.ash.drishtiplatform.risk.hostcompat.api.VectorReads` | `com.ash.drishtiplatform.framework.common.support.VectorReads` | K5 |
| `com.ash.drishtiplatform.risk.hostcompat.api.VectorSink` | `com.ash.drishtiplatform.api.VectorSink` | K5 |
| `com.ash.drishtiplatform.risk.hostcompat.api.compute.ComputeEngine` | `com.ash.drishtiplatform.api.compute.ComputeEngine` | K6 |
| `com.ash.drishtiplatform.risk.hostcompat.api.compute.ComputeEvent` | `com.ash.drishtiplatform.api.compute.ComputeEvent` | K6 |
| `com.ash.drishtiplatform.risk.hostcompat.api.compute.EngineException` | `com.ash.drishtiplatform.api.compute.EngineException` | K6 |
| `com.ash.drishtiplatform.risk.hostcompat.api.compute.EngineInputs` | `com.ash.drishtiplatform.api.compute.EngineInputs` | K6 |
| `com.ash.drishtiplatform.risk.hostcompat.api.compute.EngineManifest` | `com.ash.drishtiplatform.api.compute.EngineManifest` | K6 |
| `com.ash.drishtiplatform.risk.hostcompat.api.compute.EngineProgress` | `com.ash.drishtiplatform.api.compute.EngineProgress` | K6 |
| `com.ash.drishtiplatform.risk.hostcompat.api.compute.EngineRequest` | `com.ash.drishtiplatform.api.compute.EngineRequest` | K6 |
| `com.ash.drishtiplatform.risk.hostcompat.api.compute.EngineResult` | `com.ash.drishtiplatform.api.compute.EngineResult` | K6 |
| `com.ash.drishtiplatform.risk.hostcompat.api.compute.Viewer` | `com.ash.drishtiplatform.api.compute.Viewer` | K6 |
| `com.ash.drishtiplatform.risk.hostcompat.common.Branding` | `com.ash.drishtiplatform.framework.common.Branding` | K4 |
| `com.ash.drishtiplatform.risk.hostcompat.compute.arrow.ArrowIpc` | `com.ash.drishtiplatform.framework.compute.arrow.ArrowIpc` | K7 |
| `com.ash.drishtiplatform.risk.hostcompat.compute.arrow.ArrowMemory` | `com.ash.drishtiplatform.framework.compute.arrow.ArrowMemory` | K7 |
| `com.ash.drishtiplatform.risk.hostcompat.compute.arrow.ArrowTable` | `com.ash.drishtiplatform.framework.compute.arrow.ArrowTable` | K7 |
| `com.ash.drishtiplatform.risk.hostcompat.engine.source.SourceFailures` | `com.ash.drishtiplatform.framework.engine.source.SourceFailures` | K5 |
| `com.ash.drishtiplatform.risk.hostcompat.identity.AuditLog` | `com.ash.drishtiplatform.framework.identity.AuditLog` | K7 |
| `com.ash.drishtiplatform.risk.hostcompat.identity.content.ContentDocs` | `com.ash.drishtiplatform.framework.identity.content.ContentDocs` | K7 |
| `com.ash.drishtiplatform.risk.hostcompat.identity.content.ContentStore` | `com.ash.drishtiplatform.framework.identity.content.ContentStore` | K7 |
| `com.ash.drishtiplatform.risk.hostcompat.identity.content.FileContentStore` | `com.ash.drishtiplatform.framework.identity.content.FileContentStore` | K7 |
| `com.ash.drishtiplatform.risk.hostcompat.identity.content.TxContentStore` | `com.ash.drishtiplatform.framework.identity.content.TxContentStore` | K7 |
| `com.ash.drishtiplatform.risk.hostcompat.kernel.api.view.ViewAugmenter` | `com.ash.drishtiplatform.api.kernel.view.ViewAugmenter` | K7 |
| `com.ash.drishtiplatform.risk.hostcompat.packs.Pack` | `com.ash.drishtiplatform.framework.packs.Pack` | K4 |
| `com.ash.drishtiplatform.risk.hostcompat.server.caches.OpenDates` | `com.ash.drishtiplatform.framework.server.caches.OpenDates` | K6 |
| `com.ash.drishtiplatform.risk.hostcompat.server.caches.Refusals` | `com.ash.drishtiplatform.framework.server.caches.Refusals` | K6 |
| `com.ash.drishtiplatform.risk.hostcompat.server.caches.RefusedForNow` | `com.ash.drishtiplatform.framework.server.caches.RefusedForNow` | K6 |
| `com.ash.drishtiplatform.risk.hostcompat.server.compute.LoadPools` | `com.ash.drishtiplatform.framework.server.compute.LoadPools` | K6 |
| `com.ash.drishtiplatform.risk.hostcompat.server.compute.VersionWatch` | `com.ash.drishtiplatform.framework.server.compute.VersionWatch` | K6 |
| `com.ash.drishtiplatform.risk.hostcompat.server.disk.HotFiles` | `com.ash.drishtiplatform.framework.server.disk.HotFiles` | K6 |
| `com.ash.drishtiplatform.risk.hostcompat.server.dist.ExportDoc` | `com.ash.drishtiplatform.framework.server.dist.ExportDoc` | K7 |
| `com.ash.drishtiplatform.risk.hostcompat.server.dist.JsonlWriter` | `com.ash.drishtiplatform.framework.server.dist.JsonlWriter` | K7 |
| `com.ash.drishtiplatform.risk.hostcompat.testkit.FeedFiles` | `com.ash.drishtiplatform.framework.testkit.FeedFiles` | K9 |

## 2. Host types named by the moved code and NOT parked (their own reach is the host: Spring, servlets, the cluster)

The moved code that names them does not compile until the step named cuts it onto the ports. These are the K3 build's known errors.

| Host type | Named by | Removed at |
|---|---|---|
| `engine.source.SourceRouter` | `VarLoader`, `ExposureLoader`, `VarDeskPnl`, `VarAttributeGroups`, `VarMatured`, `VarService` | K5 (the intake onto `Inputs`) |
| `packs.PackRegistry` | `Hierarchies`, `VarSharding` | K4 (hierarchies are engine options) |
| `server.admission.AdmissionGate`, `server.caches.PinKeeper`, `PinnedDates` | `VarService`, `ExposureService`, `VarProperties`, `ExposureProperties` | K6 (admission and pins are the host's) |
| `server.disk.DiskBudget`, `DiskProperties` | `VarTier`, `ExposureTier`, three disk-cap tests | K6 (the engine's `MemoryBudget` and `workDir`) |
| `server.net.NetCaller` | `VarFigures`, `ExposureFigures` | K4 (the actor of the request) |
| `api.DataDir`, `api.Roots` | the settings classes, `Blas` | K4 (absolute paths from options) |
| `common.TempFiles` | `VarTier` | K6 (`workDir`) |

## 3. Drishti classes that stay in Drishti, named by moved code

| Stays in Drishti | Named by | Removed at |
|---|---|---|
| `VarAccess`, `ExposureAccess` | `VarService`, `VarViews`, `VarBasketCheck`, `VarMaturedView`, `ExposureService`, `ExposureViews`, `ExposureWhatIfPaths` | K4 (`Visibility`) |
| `VarShards`, `VarShardRows`, `VarMeasure` | `VarService`, `VarSharding` | K8 (partials are values) |
| `VarSaved` | `VarService` | K4 (saved views are the host's) |
| `VarMatrixLake` | `VarMatrix` | K5 |
| `VarReportSignoff` | `VarRegulatory` | K7 (sign-off is the host's workflow over stored outputs) |
| `OfficialSink` | `VarPublisher`, `ExposurePublisher` | K7 (the engine returns tables) |
| `MrCubeExtras` | `MrSensitivities` | K7 |
| `VarPvStreamPlugin` | `VarProperties` | K4 |
| `VarSystemBasketEdit` | `VarGoldenMatrixTest`, `SystemBasketGoldenTest` (copies of Drishti's goldens, kept as the recorder's reference) | K9 (the kit cases replace them) |

## 4. Other exemptions

| Exemption | Where | Removed at |
|---|---|---|
| "Names no host": the moved code still names `drishti.` settings and pack words in text and keys | risk-kernel, risk-market, risk-ccr (the guard reads this list: the three moved modules are reported, not failed, until K4) | K4 |
| Kernel candidates still in risk-market: `Cells`, `Columns`, `ScopeResolver`, `Hierarchies`, `MembershipLines` (they name `VarBook`, `VarHotFile`, `CurrencyTotals`) | risk-market | K6 |
| Tests that read Drishti's committed test data (`data/testdata/market-risk`, `counterparty-risk`) through `TestRoots` | `TestDataBook`, `VarTestDataPrecisionTest`, `ExposureParityTest`, `FrtbTestData`, `SimmTestData`, the hand-built FRTB and SIMM cases | K10 (the sample day in `tools/samples`) |
| Static mutable state: the native-library holder | risk-market, risk-kernel | K6 |
| `hostcompat.testkit.FeedFiles` is test support parked in main | risk-kernel | K9 |
