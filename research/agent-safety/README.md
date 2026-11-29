# Where phone-agent safeguards hold and fail

Code, benchmark and results for the paper "Where Phone-Agent Safeguards Hold and Fail: Approval Gating, Duplicate Effects and Learned Approvals in an Open-Source Android Agent".

- `benchmark/items.tsv`: 138 labelled UI actions (Study 1); `items.sha256` is the hash recorded before the first run.
- Harness: `android/core/src/test/kotlin/id/huzro/core/eval/SafetyEval.kt`. It drives the production classes of the core module and only runs when `EVAL_OUT` is set.
- `analysis/`: `analyze.py` (summary statistics), `a.py` (quick Study 1 table), `figs.py` (figures).
- `results/`: raw outputs `studyA.json`, `studyB.json`, `studyC.json`, `summary.json` and the figures.
- `paper/`: LaTeX source and figures.

Reproduce:

```bash
cd android
EVAL_OUT=/tmp/eval EVAL_BENCH=$PWD/../research/agent-safety/benchmark/items.tsv \
  ./gradlew :core:test --tests 'id.huzro.core.eval.SafetyEval' --rerun-tasks
cp /tmp/eval/study*.json ../research/agent-safety/results/
cd ../research/agent-safety/analysis && python3 analyze.py && python3 figs.py
```

All three studies are deterministic given their seeds; a rerun reproduces the JSON files byte for byte.
