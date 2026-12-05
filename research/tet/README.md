# TET E4: branching (pilot)

Plan: `PREREG_E4.md` (committed before the run). One parent checkpoint (resident "Sela", ten memories) is forked into
two branches that each write twelve memory notes; divergence is the mean absolute difference in P(yes) over 16 probes.

| Model | Divergence, identical inputs | Divergence, different experiences | Seeds with different > identical | p (one-sided) |
|---|---|---|---|---|
| Qwen2.5-0.5B (preregistered pilot) | 0.07 | 0.20 | 5 of 5 | 0.031 |
| gpt-6.1-sol | 0.00 | 0.20 | 5 of 5 | 0.031 |
| qwen3.8-max | 0.03 | 0.35 | 5 of 5 | 0.031 |

0.031 is the smallest p attainable with five seeds. Editing branch 1 after the split did not change branch 2 for the
local model (0.00); API models answer the same probes slightly differently on repeat (0.04-0.14), which sets their
noise floor. With a shared memory log the edit reaches both (0.13-0.35). The deepseek-v4-pro run was stopped by a
provider outage. Results: `results/e4_summary.json`.
