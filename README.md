---
# Copyright (c) 2026 Ashutosh Sinha <ajsinha@gmail.com>. All rights reserved. Drishti Risk. Proprietary: see LICENSE.
name: Drishti Risk
summary: >-
  Market risk and counterparty credit risk as engines: historical and parametric VaR, ES, backtesting, stress windows, intraday, what-if,
  FRTB-SA, exposure (EE, EPE, PFE), pre-deal checks and limits, each figure explained and with its formula workbook. Delivered to a
  host as two engine JARs that register the engines market-risk and ccr on the engine API; usable by an embedder through its own facade.
status: the market-risk and ccr engines are built, proven by the engine kit and by recorded cases of Drishti's own figures; the liquidity and climate lines are modules with no registered engine
docs: [README.md, docs/quant/README.md, docs/quant/MEASURES.md, java/SPLIT_EXEMPTIONS.md]
coordinates: {groupId: com.ash.drishtiplatform.risk, package: com.ash.drishtiplatform.risk (+ .spi, .contract, .table, .explain, .workbook), bom: com.ash.drishtiplatform.risk:risk-bom}
java: 25
modules: [risk-api, risk-quant, risk-kernel, risk-market, risk-ccr, risk-liquidity, risk-climate, risk-engine-market, risk-engine-ccr, risk-engine-liquidity, risk-engine-climate, risk-bom, risk-guards]
depends-on: [engine-api (com.ash.drishtiplatform.api.engine), drishti-tools (tools-xlsx, tools-codec, tools-files), Drishti Lake (contract model), Rachana core; all provided by the host]
commands: {build: "cd java && ./mvnw clean verify"}
consumers: [the Drishti Banking application (the two engine JARs, installed into its own engines folder, never a Maven dependency), any engine host, embedders through the risk-api facade]
licence: proprietary (LICENSE)
---

# Drishti Risk

> Part of **Drishti 2027.1**, limited availability (internal and partner sites): [release page](https://github.com/drishti-platform/drishti-platform/releases) · [known limitations](https://github.com/drishti-platform/drishti/blob/main/docs/KNOWN_LIMITATIONS.md).

**Market and counterparty risk as engines, one JAR for any host.**

Author: Ashutosh Sinha. Proprietary. All rights reserved (see [LICENSE](LICENSE)).

Drishti Risk computes the figures a risk desk and its regulators ask for, from the numbers a customer's systems supply, and shows the work.
It never prices: scenario P&L, simulated exposure paths and sensitivities come in; every figure, its explanation and its formula workbook go out.

| Line | Engine id (product id) | What it answers |
|---|---|---|
| Market risk | `market-risk` (`drishti-risk-market`) | historical and parametric VaR and ES on any scope of a hierarchy (headline, components, marginal and incremental figures, horizons, confidence levels), stress windows, backtests and the regulatory traffic light, the official history and statistics, the intraday overlay, what-if on supplied vectors, system baskets, currencies and scenario FX, sensitivity ladders, FRTB-SA, the regulatory report, limits |
| Counterparty credit risk | `ccr` (`drishti-risk-ccr`) | exposure profiles from supplied simulator paths (EE, EPE, EEPE, PFE), contributions by netting set, counterparty and trade, netting and collateral (CSA terms), the official exposure, what-if on the paths (and a conservative add-on proxy whose SA-CCR scale is supplied with each candidate), the pre-deal check |
| Liquidity, climate | none yet | modules with no engine registered; their engine JARs carry no descriptor |

Every engine here is built on the engine API (`com.ash.drishtiplatform.api.engine:engine-api`, JDK only) and proven without any host by the API's kit. Both
declare `explain` and `workbook`: a figure carries the rows and formula steps that made it, and a workbook recomputes it with live formulas. The exact
inputs, outputs, parameters and refusal codes of each engine are in its descriptor (`java/risk-engine-market/src/main/resources/META-INF/drishti-engine/market-risk.engine.yaml`,
`java/risk-engine-ccr/src/main/resources/META-INF/drishti-engine/ccr.engine.yaml`); a host shows them.

The market-risk engine applies a caller's node grants itself: a figure holds the granted rows only, and what a grant does not allow (single
positions or trades of a node granted at `aggregate` level, or an output the grants do not cut) is refused with `ENG-4003`, in fixed words that
name no id and no count.

## Version 0.7.2

Drishti Risk 0.7.2 (Drishti s16) is built on the engine API 1.4.0, Drishti Lake 0.11.4, Drishti Math 0.4.0 and Drishti Tools 1.3.1, and is the pin of Drishti Banking 1.9.0.
The engines' figures, refusals and descriptors are unchanged.

## How a host or an application uses it

A host receives **two files**, `drishti-risk-market-<version>.jar` and `drishti-risk-ccr-<version>.jar`, built by the `package` phase of `risk-engine-market` and
`risk-engine-ccr` into their `target/` folders. Copy them into the host's engine lib folder: each registers one engine over the shared kernel, checks the versions it
was built against, and needs the product id (`drishti-risk-market`, `drishti-risk-ccr`) in the host's licence. The platform libraries (engine API, Drishti Tools, Lake, Rachana, Drishti Math with its OpenBLAS natives)
are the host's and are never inside the JARs; Drishti Quant and the risk kernel are. The Drishti Banking application pins this repository (`drishti.risk.version`) and
installs the two JARs into its own engines folder; it is never a Maven dependency of a host. An embedder with no host calls the facade of `risk-api` (`RiskRuntime`, `RiskDay`, `MeasureQuery`).

## Modules

| Module | What it holds |
|---|---|
| `risk-api` | the embedder's facade (`RiskRuntime`, `RiskDay`, `MeasureQuery`, `Scope`, `Lens`), the module SPI (`RiskModule`, `Measure`, `Explainer`, `Playground`, `LimitRule`, `ReportDefinition`, `Book`), contract names and `RiskException`; depends on engine-api only |
| `risk-quant` | Drishti Quant, the one home of finance formulas: VaR, ES, backtests, stress windows, exposure and FRTB-SA maths as pure functions over arrays; depends on Drishti Math and the JDK only, never prices, bundled into each engine JAR ([docs/quant](docs/quant/README.md)) |
| `risk-kernel` | what every line of business shares: scenario-vector stores and deterministic sums, linear algebra (pure Java always, OpenBLAS when it loads), scopes and hierarchies from promoted columns, limits, the playground workbook framework; `hostcompat` holds the few host-shaped types the move left ([java/SPLIT_EXEMPTIONS.md](java/SPLIT_EXEMPTIONS.md)) |
| `risk-market` | the market-risk line: sessions and days over the vector stores, VaR and ES by historical and parametric methods, horizons, backtests, stress windows, intraday overlay, what-if, system baskets, period statistics, sensitivities, FRTB-SA scoping, the workbooks |
| `risk-ccr` | the counterparty line: exposure from supplied paths, collateral, pre-deal check, what-if paths, the official exposure |
| `risk-liquidity`, `risk-climate` | the liquidity and climate lines of business (modules with no engine registered) |
| `risk-engine-market`, `risk-engine-ccr` | a descriptor (`META-INF/drishti-engine/<id>.engine.yaml`) and a thin engine over the line; the package phase shades the JAR a host copies; the engine kit runs on that JAR in the build |
| `risk-engine-liquidity`, `risk-engine-climate` | no descriptor and no registered engine |
| `risk-bom` | one version for every module (for an embedder; a host receives the engine JARs) |
| `risk-guards` | the repository's rules, as tests |

A line of business depends on `risk-api`, `risk-kernel` and Drishti Quant (`risk-quant`, a library tier, not a line) only, never on another line.
Java packages are under `com.ash.drishtiplatform.risk` (and `com.ash.drishtiplatform.quant` for Quant).

## Folders

| Folder | What |
|---|---|
| `java/` | the Maven reactor and its wrapper (`mvnw`, `mvnw.cmd`), the modules above, `SPLIT_EXEMPTIONS.md` (the list of what the code still owes its first host; it only shrinks) |
| `tck/` | the engine kit's data: `cases/` (written by hand, per engine), `recorded/` (answers recorded from Drishti's own figures, data under `data/`), `harvested/` (one folder per engine) |
| `docs/quant/` | Drishti Quant: the line between Math, Quant and the engines, the measures and the generated per-class reference |
| `tools/` | `samples/pvgen` (stand-in pricing-system scripts that write sample scenario rows as JSON Lines; see their docstrings), `split/` (the recorder and the move's tools) |
| `run-configs/`, `drishti-risk.code-workspace` | the IDE launchers (below) |

## The rules (risk-guards)

| Guard | Rule |
|---|---|
| `NamesNoHostTest` | no source names Drishti's code, a `DRS-` code, a `drishti.` setting, Spring, or a host word (pack, mnemonic, Sutra); risk-api depends on engine-api only and imports the JDK, the engine API and its own packages |
| `LicenceHeaderAndLineCapTest` | the copyright header on every source; 2,500 lines at most |
| `LaunchersTest` | the IDE launchers follow the platform launcher standard and the workspace mirrors them |
| `LineOfBusinessIsolationTest` | a line of business depends on `risk-api`, `risk-kernel` and `risk-quant` only, never on another line |
| `WorkbookNamesOneHomeTest` | the workbook answer-row names (`OUT_`, `KEY_`) are written in one place only |
| `QuantTierTest` | Quant imports the JDK, itself and Drishti Math only, names no price, payoff or instrument, and no engine class repeats a Quant class name |

The reactor bans Drishti framework artifacts and Spring in any scope (enforcer); Jackson is not banned yet: moved code still uses it, and the ban returns when that code no longer needs it.

## Install and build

JDK 25. The family installs in this order, each from its release tag: **Drishti Tools, Rachana, Drishti Lake, Drishti Math and Drishti API, then Drishti Risk**
(the platform's `build_all.py` builds them in order; the versions that go together are in the index repository's
[COMPATIBILITY.md](https://github.com/drishti-platform/drishti-platform/blob/main/COMPATIBILITY.md)). The pins are in `java/pom.xml`.

```text
cd java && ./mvnw clean verify                                         # every module, the engine kit on both engine JARs, the guards (Windows: mvnw.cmd)
./mvnw clean verify -pl risk-quant -am                                 # one module and what it needs
git checkout vX.Y.Z && cd java && ./mvnw clean install -DskipTests     # install a release (tag only)
```

Never `install` from a working tree into `~/.m2`. Tests write under each module's `target/`; the build never needs Docker or a network beyond what the Maven repository holds.

## Build and run in the IDE

| IDE | How |
|---|---|
| IntelliJ IDEA | open the repository root and link `java/pom.xml` (JDK 25 as the project SDK; Maven runner JRE: Use Project JDK); the launchers in `run-configs/` are `Risk: build all`, `Risk: test`, `Risk: check guards`, `Risk: install release (tag only)` |
| VS Code | open `drishti-risk.code-workspace`: tasks of the same four names, JDK 25 in `java.configuration.runtimes` |
| PyCharm | only for `tools/` (standard library Python, no environment to create); there are no Python tests to run here |

## Documents

| Document | What |
|---|---|
| [docs/quant/README.md](docs/quant/README.md) | Drishti Quant: the line, the rules, the packages |
| [docs/quant/MEASURES.md](docs/quant/MEASURES.md) | each measure and the class that is its one home |
| [docs/quant/reference/](docs/quant/reference/quant.var.md) | per-class reference, generated (`-Dquant.docs.write=true` on `QuantReferenceTest`; the build checks it) |
| [java/SPLIT_EXEMPTIONS.md](java/SPLIT_EXEMPTIONS.md) | what the code still owes its first host |
| [CHANGELOG.md](CHANGELOG.md) | what changed when |
