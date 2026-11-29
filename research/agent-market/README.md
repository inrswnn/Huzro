# Manipulation within the mandate (simulated market)

How much other agents can take from a representation's autonomous wallet after its owner's death, with each layer
of the wallet guard switched on and off.

- Guard (production code): `android/core/src/main/kotlin/id/huzro/core/Economy.kt` (`Mandate`, `WalletGuard`)
- Unit tests: `android/core/src/test/kotlin/id/huzro/core/EconomyTest.kt`
- Simulation: `android/core/src/test/kotlin/id/huzro/core/eval/MarketEval.kt` (runs only when `EVAL_OUT` is set)
- Results: `results/market.json` (raw), `results/summary.json`, figures
- Analysis: `python analysis/analyze.py results/market.json results`

Reproduce:

```sh
cd android
EVAL_OUT=/tmp/market ./gradlew :core:test --tests '*MarketEval*'
```

The language model is not simulated; it is reduced to a susceptibility s, the probability that an attempt makes the
agent propose the attacker's transaction. Results are deterministic for a given seed.
