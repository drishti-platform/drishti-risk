---
# Copyright (c) 2026 Ashutosh Sinha <ajsinha@gmail.com>. All rights reserved. Drishti Risk. Proprietary: see LICENSE.
name: Drishti Risk
summary: >-
  Market risk and counterparty credit risk as engines: historical and parametric VaR, ES, backtesting, stress windows, intraday, what-if,
  FRTB-SA, SIMM, exposure (EE, EPE, PFE), pre-deal checks and limits, each figure explained and with its formula workbook. Delivered to a
  host as one JAR that registers the engines market-risk and ccr on the engine API; usable by an embedder through its own facade.
status: 0.2.6; the market-risk and ccr engines are built, proven by the engine kit and by recorded cases of Drishti's own figures; the liquidity and climate lines are modules with no registered engine
coordinates: {groupId: com.ash.drishtiplatform.risk, package: com.ash.drishtiplatform.risk (+ .spi, .contract, .table, .explain, .workbook), bom: com.ash.drishtiplatform.risk:risk-bom}
java: 21
modules: [risk-api, risk-kernel, risk-market, risk-ccr, risk-liquidity, risk-climate, risk-engine-market, risk-engine-ccr, risk-engine-liquidity, risk-engine-climate, risk-bom, risk-guards]
depends-on: [engine-api 0.10.0 (com.ash.drishtiplatform.api.engine), drishti-tools 1.2.0 (tools-xlsx, tools-codec, tools-files), Drishti Lake 0.9.6 (contract model), Rachana core; all provided by the host]
commands: {build: "cd java && ./mvnw clean verify"}
consumers: [the Drishti Banking application (the two engine JARs, installed into its own engines folder, never a Maven dependency), any engine host, embedders through the risk-api facade]
licence: proprietary (LICENSE)
---

# Drishti Risk

**Market and counterparty risk as engines, one JAR for any host.**

Author: Ashutosh Sinha. Proprietary. All rights reserved (see [LICENSE](LICENSE)).

The product is built and proven without any host: it compiles against the engine API (`com.ash.drishtiplatform.api.engine:engine-api`, JDK only) and, as
provided platform libraries, drishti-tools' `tools-xlsx`, `tools-codec` and `tools-files`, Lake's contract model and Rachana core. A host receives
**two files**, `drishti-risk-market-<version>.jar` and `drishti-risk-ccr-<version>.jar`, copied into its engine lib folder; each registers one engine
(`market-risk`, `ccr`) over the shared risk kernel, and each has its own product id (`drishti-risk-market`, `drishti-risk-ccr`) that a host's licence
must grant. The Drishti Banking application pins this repository (`drishti.risk.version`; Banking 1.2.0 requires Risk 0.2.6) and installs the two JARs into its own folder.

Version 0.2.6 builds on Drishti API 0.10.0 (`drishti.engine.version`), Drishti Tools 1.2.0 and Drishti Lake 0.9.6 (`java/pom.xml`); the versions that go together are in the index repository's `COMPATIBILITY.md`.

## Modules

| Module | What it holds |
|---|---|
| `risk-api` | the embedder's facade (`RiskRuntime`, `RiskDay`, `MeasureQuery`), the module SPI (`RiskModule`, `Measure`, `Explainer`, `Playground`, `LimitRule`, `ReportDefinition`), contract names and `RiskException`; depends on engine-api only |
| `risk-kernel` | what every line of business shares: scenario-vector stores and deterministic sums, linear algebra (pure Java always, OpenBLAS when it loads), scopes and hierarchies from promoted columns, limits, method choices, the playground workbook framework |
| `risk-market` | historical and parametric VaR and ES (the ranked tail rule and an optional smoothed tail rule), backtesting, stressed windows, 10-day, currencies and scenario FX, intraday overlay, what-if on supplied vectors, system baskets, period statistics, regulatory reports, sensitivities, the MR cube, FRTB-SA |
| `risk-ccr` | exposure from supplied simulator paths (EE, EPE, EEPE, PFE), netting and collateral, pre-deal check, what-if paths, the official exposure, SIMM, the SA-CCR and FVA playgrounds |
| `risk-liquidity`, `risk-climate` | the liquidity and climate lines of business (modules with no engine registered) |
| `risk-engine-market`, `risk-engine-ccr` | a descriptor (`META-INF/drishti-engine/<id>.engine.yaml`) and a thin engine over the line; the package phase shades the line's JAR a host copies (platform packages stay the host's) |
| `risk-engine-liquidity`, `risk-engine-climate` | no descriptor and no registered engine |
| `risk-bom` | one version for every module (for an embedder; a host receives the engine JARs) |
| `risk-guards` | the repository's rules, as tests |

A line of business depends on `risk-api` and `risk-kernel` only, never on another line. `tck/` holds the engine kit's cases (`cases/`, written by hand), the
recorded results of Drishti's own figures (`recorded/`, with their data under `data/`) and `harvested/` (one folder per engine).

## The rules (risk-guards)

| Guard | Rule |
|---|---|
| `NamesNoHostTest` | no source names Drishti's code, a `DRS-` code, a `drishti.` setting, Spring, or a host word (pack, mnemonic, Sutra); risk-api depends on engine-api only and imports the JDK, the engine API and its own packages |
| `LicenceHeaderAndLineCapTest` | the copyright header on every source; 2,500 lines at most |
| `LaunchersTest` | the IDE launchers follow the platform launcher standard and the workspace mirrors them |
| `LineOfBusinessIsolationTest` | a line of business depends on `risk-api` and `risk-kernel` only, never on another line |
| `WorkbookNamesOneHomeTest` | the workbook answer-row names (`OUT_`, `KEY_`) are written in one place only |

The reactor bans Drishti artifacts, Spring and Jackson in any scope (enforcer).

## Install and build

The family installs in this order: **Drishti Tools (tag) -> Rachana (tag) -> Drishti Lake (tag) -> Drishti API (tag) -> Drishti Risk**.

```text
cd java && ./mvnw clean verify                          # JDK 21 or later
git checkout vX.Y.Z && cd java && ./mvnw clean install -DskipTests     # install a release (tag only)
```

## Build and run in the IDE

Launchers live in `run-configs/` (IntelliJ: open the repository root and link `java/pom.xml`; VS Code: open `drishti-risk.code-workspace`):
`Risk: build all`, `Risk: test`, `Risk: check guards`, `Risk: install release (tag only)`.
