---
# Copyright (c) 2026 Ashutosh Sinha <ajsinha@gmail.com>. All rights reserved. Drishti Risk. Proprietary: see LICENSE.
name: Drishti Quant
summary: >-
  The one home of finance formulas of the platform: VaR and ES as measures and their rules, component, marginal and incremental figures,
  parametric and weighted forms, horizons, backtests and traffic lights, the what-if arithmetic, exposure statistics (EE, EPE, EEPE, PFE),
  SIMM, FRTB-SA. Stateless pure functions on supplied numbers; depends on Drishti Math and the JDK only; never prices.
status: built in drishti-risk as the module risk-quant; its own repository (drishti-quant) later, on a trigger (below)
coordinates: {groupId: com.ash.drishtiplatform.risk, artifactId: risk-quant, package: com.ash.drishtiplatform.quant}
java: 21
depends-on: [Drishti Math (math-core, provided by the host, exact version)]
consumers: [the Risk engines (shaded into each engine JAR), the Drishti Banking module (exact pin, carried in its .dmod), future source-system and finance modules]
licence: proprietary (LICENSE)
---

# Drishti Quant

**The one home of finance formulas.** Numbers in, numbers out: a finance convention or measure applied to numbers somebody else supplied.

## The line

| Tier | What it holds | Where |
|---|---|---|
| Math | numbers in, numbers out, no finance meaning in any name: sorting, order statistics, quantiles, covariance, Cholesky, distributions, hypothesis tests, interpolation, optimisation, random numbers, quadratic forms | Drishti Math (host-provided library) |
| **Quant** | a finance convention or measure on supplied numbers: VaR and ES (rank rule, near-tie rule, kth-worst, interpolated, smoothed, weighted), component, marginal and incremental figures, parametric VaR, horizon scaling, the what-if arithmetic, backtest exception counting and the Basel zones, exposure statistics, SIMM, FRTB-SA formulas and parameters, tenor buckets | `risk-quant` (this module) |
| Engines | data-shaped work: scenario P&L assembly (VarBook, hot files, scopes, stress-window scoping), exposure books, sessions, the engine API | `risk-market`, `risk-ccr`, the engine modules |
| Pricing | nowhere: Drishti is not a valuation engine (pricers, curve bootstrapping from instruments, Greeks from models are not built) | |

## Rules

- **Depends on Drishti Math and the JDK only** (`QuantTierTest`): the pom's one main dependency is `math-core`, version-pinned and `provided` (the host gives Math to engines and modules); every import is `java.*`, `com.ash.drishtiplatform.quant.*` or `com.ash.drishtiplatform.math.*`. Math never names Quant or any finance word.
- **Never prices**: no public name contains price, payoff, greeks, quantlib, bootstrap or instrument (`QuantTierTest`).
- **One copy**: no class of an engine module has the name of a Quant class (`QuantTierTest`); Banking holds none either (its guards).
- **Stateless**: no I/O, no clock, no global state; a parameter file's reader (the YAML parser) is passed in by the caller.
- **Who may depend on it, pinned to the exact version**: the Risk engines (bundled into each engine JAR, never host-provided), Banking and future source-system or finance modules (carried in the `.dmod`). Never: the framework, Drishti API and the engine kit, the platform engines, Rachana, Lake, Elements (their guards name it).
- **Bit for bit**: the golden vectors in `java/risk-quant/src/test/resources/golden/` were recorded on the code before it moved and are replayed by `QuantGoldenMarket` and `QuantGoldenCcr` (`-Dquant.golden.record=true` re-records, which only the owner's gate may do).

## Packages

| Package | Classes |
|---|---|
| `quant.var` | `VarMath` (ranks, rules, ES, components), `VarCalc` (settings, measures, contributions, histogram), `VarLens` (horizons, confidences), `StressWindows`, `VarWhatIfMath`, `Backtest` (exceptions, zones, Kupiec, Christoffersen), `ParametricVar`, `WeightedVar` (weighted and age-weighted VaR and ES, volatility scaling), `ParametricForms` (Student t, Cornish-Fisher, the normal portfolio form) |
| `quant.exposure` | `ExposureMath`, `ExposureWhatIfMath`, `ExposureGrid`, `CsaTerms`, `LimitMeasure`, `TenorBucket` |
| `quant.simm` | `Simm`, `SimmMath`, `SimmParams`, `SimmInput`, `SimmChoices`, `SimmCompare`, `SimmExamples` |
| `quant.frtb` | `FrtbSa`, `Sbm`, `SbmModel`, `SbmCorrelations`, `Drc`, `Rrao`, `FrtbInput`, `FactorDictionary`, `FrtbChoices`, `FrtbCompare`, `FrtbExamples`, `FrtbParams` (+ the parameter files under `resources/.../frtb/params/`) |
| `quant.method` | `MethodChoices` (named switches of a measure's method choices) |

The signatures are the generated reference ([quant.var](reference/quant.var.md), [quant.exposure](reference/quant.exposure.md), [quant.simm](reference/quant.simm.md), [quant.frtb](reference/quant.frtb.md), [quant.method](reference/quant.method.md)) (`QuantReferenceTest` writes and checks it); the measures' narratives are [MEASURES.md](MEASURES.md) (weighted and parametric forms), Banking's `VAR_GUIDE.md`, `EXPOSURE_GUIDE.md` and `FRTB_SA_GUIDE.md` (the rest, one home each).

## Its own repository, later

Drishti Quant is a module of drishti-risk today: about 7,000 lines whose only users are Risk and Banking, so a repository of its own would cost a release line, a gate and a compatibility row for nothing. The package name is repository-neutral (`com.ash.drishtiplatform.quant`), so a move to `drishti-quant` needs no rename. The trigger: a consumer that is neither Risk nor Banking, or content that is not risk (calendars, performance analytics, a pricing library).
