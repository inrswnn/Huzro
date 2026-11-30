# Digital Continuity Protocol

- Protocol: `android/core/src/main/kotlin/id/huzro/core/Continuity.kt` (on top of the Legacy `ActivationGate`)
- Tests: `android/core/src/test/kotlin/id/huzro/core/ContinuityTest.kt`
- Exhaustive check: `android/.../eval/ContinuityEval.kt` (`EVAL_OUT=<dir> ./gradlew :core:test --tests '*ContinuityEval*'`)
- Results: `results/continuity_bfs.json` (after the fix), `results/first_run_finding.json` (what the first run found)
