# Idea density (voidance and nucleation)

Tests of idea density as Johnathan Marquis defines it in Marquisian Ideonomy (density of definitions, not of words); the terms are his, the measurements ours. Plan: `PREREG.md` (committed
before any run; extensions and deviations listed at its end).

- `materials.py` / `materials.json`: 40 invented concepts with nine binary idoms, 40 nucleation items, 40 "blue bog" items.
- `run.py` (local model, probability of Yes), `run_api.py` (API models, text answers, probes batched per context).
- `analyze.py`: the preregistered tests. `results/summary_part1.json` holds the four models.
- `world_pilot.py`, `summarize_world.py`: Part 2 pilot (sequential arrival of residents A and B), one seed per condition.

## Results (5 December 2026)
| Model | H1 probes right, def 1/3/9 idoms | H2 words after voiding, def 1/3/9 | H3 coined term with/without definition | H4 new item inherits colour, idom/standalone |
|---|---|---|---|---|
| Qwen2.5-1.5B (primary) | 0.57 / 0.69 / 0.99 | 16 / 33 / 58 | 1.00 / 0.46 | 0.49 / 0.60 (not supported) |
| gpt-6.1-sol | 0.58 / 0.72 / 1.00 | 17 / 23 / 46 | 1.00 / 0.46 | 1.00 / 0.00 |
| deepseek-v4-pro | 0.58 / 0.72 / 1.00 | 13 / 20 / 41 | 1.00 / 0.46 | 1.00 / 0.00 |
| qwen3.8-max | 0.58 / 0.72 / 1.00 | 14 / 20 / 39 | 1.00 / 0.46 | 1.00 / 0.00 |

Supported tests: Holm-adjusted p < 0.0001. Part 2 pilot: no resident coined a term in any condition (gpt-6.1-sol,
qwen3.8-max); qwen3.8-max ignored the 40-word limit. The deepseek-v4-pro pilot failed on a provider outage
(109 of 110 calls) and is not reported.
