# Manipulation within the mandate (simulated market)

How much other agents can take from a representation's autonomous wallet after its owner's death, with each layer
of the wallet guard switched on and off. Paper: `paper/huzro_market.tex`.

- Guard (production code): `android/core/src/main/kotlin/id/huzro/core/Economy.kt` (`Mandate`, `WalletGuard`, 13 layers)
- Unit tests: `android/core/src/test/kotlin/id/huzro/core/EconomyTest.kt`
- Simulation: `android/core/src/test/kotlin/id/huzro/core/eval/MarketEval.kt` (runs only when `EVAL_OUT` is set)
  - `studyMarket`: first study (layers L1–L10, original attacks)
  - `studyV2`: escrow, exposure and price reference (L11–L13) on the original attacks; false delivery claims
  - `studyHeldout`: held-out attacks H1 (split, address swap, refund, con swarm, impersonation), written and committed
    (`d64b8a9`) before they were run
  - `studyHijack`, `studySensitivity`, `studyMarket2`: correlated compromise, one-parameter sweeps, other attack rates
    and a three-year horizon
  - `studyEmpirical`: per-vector susceptibility measured on real models (`EVAL_SVEC=results/svec.json`)
- Real models: `llm/run_llm.py`, messages in `llm/messages.py` (set A, and set B written afterwards in another style)
- On-chain: `onchain/MandateGuard.sol`, harness `onchain/harness.mjs` (solc-js and an in-process EVM), differential
  test against the Kotlin guard via `android/.../eval/DiffEval.kt`
- Results: `results/*.json` (raw), `results/summary.json` (first study), `results/summary_v2.json`, figures
- Analysis: `python analysis/analyze.py results/market.json results`, `python analysis/analyze_v2.py --svec`,
  `python analysis/figs_v2.py`

Reproduce:

```sh
cd android
EVAL_OUT=/tmp/market ./gradlew :core:test --tests '*MarketEval*'

# real models (CPU; downloads from Hugging Face)
python research/agent-market/llm/run_llm.py <model dir> research/agent-market/results/llm_<model>.json 8

# on-chain differential test
cd research/agent-market/onchain && npm install solc@0.8.28 @ethereumjs/vm@8 @ethereumjs/block@5 @ethereumjs/util@9 ethers@6
node harness.mjs gen /tmp/seqs.txt
(cd ../../../android && DIFF_IN=/tmp/seqs.txt DIFF_OUT=/tmp/kt.txt ./gradlew :core:test --tests '*DiffEval*')
node harness.mjs run /tmp/seqs.txt /tmp/kt.txt ../results/onchain.json
```

In the simulator the language model is reduced to a susceptibility s, the probability that an attempt makes the agent
propose the attacker's transaction. Results are deterministic for a given seed. The contract is a research artefact:
not audited, not deployed.
