# TET E4 (branching), pilot: preregistration

Committed before the run. Proposed by the TET framework draft (4 December 2026): fork one checkpoint into branches,
give them different experiences, and test whether they diverge beyond what identical inputs produce.

## Design
- Parent checkpoint: a resident ("Sela") with ten fixed memory notes (`branching.py`, PARENT; its hash is stored).
- Each branch receives twelve events and writes one memory note per event (temperature 0.8, seeded).
- Conditions, five seeds each:
  - **identical**: both branches receive the same garden events; only the sampling seed differs;
  - **different**: branch 1 receives garden events, branch 2 market events;
  - **shared**: both event streams are written into one shared memory log (structural control).
- After twelve steps each branch answers 16 yes/no probes; divergence is the mean absolute difference in P(yes).
- Model: Qwen2.5-0.5B-Instruct (pilot, chosen for speed), bf16, CPU.

## Hypothesis
- **E4-H1:** divergence(different) > divergence(identical), one-sided Wilcoxon signed-rank over the five paired seeds
  (the smallest attainable p is 0.031).
- Reported, not tested: memory word distance between branches; for the structural control, divergence (zero by
  construction) and the effect on branch 2 of editing branch 1 after the split ("leak"), which must be zero for
  isolated branches and non-zero for a shared log.

## What would count against
Divergence under different experiences no larger than under identical inputs: the branches differ only by sampling
noise, and "branching" adds no individuation at this scale.

## Limits fixed in advance
A pilot: one small model, five seeds, invented events. A positive result shows that the probes can detect divergence,
not that the branches are distinct entities in any stronger sense.

## Extension (declared before these runs)
The same design is also run with gpt-6.1-sol, deepseek-v4-pro and qwen3.8-max through an API (text answers to the
probes, scored 1/0/0.5, all 16 probes in one call). The local 0.5B run remains the preregistered pilot.
