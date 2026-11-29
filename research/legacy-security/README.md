# Security analysis of Huzro Legacy

Code, results and paper source for "Authenticity, Activation and Privacy in a Digital-Afterlife Feature: A Security Analysis of Huzro Legacy".

- Harness: `android/core/src/test/kotlin/id/huzro/core/eval/LegacyEval.kt` (runs only when `EVAL_OUT` is set; it drives `Legacy.kt`, `Memory.kt` and `LifeLog.kt`).
- `results/`: `legacy_tamper.json` (Study 1), `legacy_longevity.json` (Study 2), `legacy_gate.json` (Study 3, exhaustive exploration of 49,659,541 operation sequences; takes about 8 minutes), `legacy_privacy.json` (Study 4) and the figure.
- `analysis/figs.py`: figure.
- `paper/`: LaTeX source.

Reproduce:

```bash
cd android
EVAL_OUT=/tmp/legacy ./gradlew :core:test --tests 'id.huzro.core.eval.LegacyEval' --rerun-tasks
```
