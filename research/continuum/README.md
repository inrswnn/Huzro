# Continuum: service-based existence economy

- Code: `android/core/src/main/kotlin/id/huzro/core/Existence.kt` (entities, existence states, backed Existence Credits,
  Proof of Contribution, existence rights, physical gateway); tests `ExistenceTest.kt`
- Simulation: `android/.../eval/ExistenceEval.kt` (`EVAL_OUT=<dir> ./gradlew :core:test --tests '*ExistenceEval.study*'`)
- Results: `results/existence.json` (raw), `results/summary.json` (`python analysis/analyze.py`)
- Paper: `paper/huzro_continuum.tex`

Exploratory study, not preregistered. Credits are prepaid computation, minted only against external payment; this is
not a token.
