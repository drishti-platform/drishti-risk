<!-- Copyright (c) 2026 Ashutosh Sinha <ajsinha@gmail.com>. All rights reserved. Drishti Risk. Proprietary: see LICENSE. -->
# Drishti Quant: the measures

Every measure is a pure function over supplied numbers; none prices. The per-method reference is generated in [reference](reference/quant.var.md)
(`QuantReferenceTest`). Each row names the class that is the one home of the measure.

| Measure | Class | Notes |
|---|---|---|
| Historical VaR and ES, rank rules (kth worst, interpolated, smoothed), near-tie rule | `quant.var.VarMath` | the rule is a switch of `VarCalc` |
| The session's VaR recipe, component and incremental VaR, tail contributions | `quant.var.VarCalc`, `VarLens` | |
| Stress windows | `quant.var.StressWindows` | |
| What-if VaR | `quant.var.VarWhatIfMath` | |
| Backtesting (traffic-light zones, exceptions) | `quant.var.Backtest` | |
| Parametric VaR and ES (normal, Student t, weighting) | `quant.var.ParametricVar`, `ParametricForms` | forms with no twin came from Drishti Math |
| Weighted-scenario VaR and ES, age weights, volatility scaling | `quant.var.WeightedVar` | came from Drishti Math |
| Exposure EE, EPE, EEPE, PFE; collateral models; limits; tenor buckets | `quant.exposure.*` | |
| ISDA SIMM margin from sensitivities and supplied parameters | `quant.simm.*` | |
| FRTB-SA: sensitivities-based method, default risk charge, residual risk add-on | `quant.frtb.*` | |

Refusals are `QuantException` (a cause and a detail); the engines map the cause to the platform's code.
