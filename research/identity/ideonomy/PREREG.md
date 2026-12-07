# Ideonomy measures on a digital representation: replication plan

A first run of these tests was made in late November 2026 and its code and results were lost before they were
committed. This is a rerun with the code rewritten from the recorded design. It is **not blind**: the first run's
headline results were known when this file was written. It is committed before the rerun.

## Source of the terms
The terms and their meanings are Johnathan Marquis's (Marquisian Ideonomy): expressiant, idom, noise N in
I_out = I_in / N, nominal voidance, nucleation, and the idea that an expressiant's influence shows in what is missing
once it is gone. Only the operational definitions below are ours.

## Setting
- Expressiant: the Owner Identity Vault of a digital representation. Ideas: held-out facts and choices of its owner.
- Datasets: the synthetic owner (`persona.py`) and the author's own data (three WhatsApp chats; choices from his own
  questionnaire answers). Private data never leaves the machine that runs the test; only aggregates are committed.
- Items: memory cloze items and preference/decision items (three phrasings each) from `bench.py items`.
- Model: Qwen2.5-1.5B-Instruct, bf16, greedy.

## Conditions
absent (no records) · k1, k2, k4 (first k retrieved records) · vault (all retrieved records) · voided (the owner's name
replaced by "this person" and evidence labels removed) · wrong (records retrieved for a different item, by a seeded
derangement).

## Measures
- Transmission T_c = (acc_c - acc_absent) / (1 - acc_absent). Noise N = 1 / T_vault (infinite when T_vault <= 0).
- Influence by absence = acc_vault - acc_absent.
- Nucleation threshold k* = smallest k in {1, 2, 4} with one-sided exact McNemar p < 0.05 against absent.

## Hypotheses (per dataset and task kind)
- H1: vault > absent (one-sided exact McNemar). H4: vault > wrong (person-specific transmission).
  Holm over H1 and H4 within each dataset and task kind.
- H2: T_vault is larger for memory than for choices (reported as a difference).
- H3: nominal voidance preserves transmission: the lower 95% bound of (voided - vault) is above -0.10.
- H5: k* exists for memory.

## Deviations from the first run
- The owner's questionnaire answers were lost with the first run's data. They are rebuilt from the author's own
  statements of his answers, which cover 16 of the 20 items (items 3, 5, 9 and 12 have no recorded answer and are
  left out). The synthetic owner keeps all 20.
- Item sets are rebuilt by `bench.py` with its fixed seed, so they should match the first run, but this cannot be
  checked.

## Extension (declared before these runs)
gpt-6.1-sol, deepseek-v4-pro and qwen3.8-max, through an API, on the synthetic owner only. The author's data is not
sent to external providers, because the chats also contain other people's messages; it is run locally only.

## Corrections after the runs (6 Dec 2026)
Found on review after the results had been shared; `ideonomy_v2.py` applies them and the v1 file is kept unchanged.
- Memory scoring matched the answer key as a substring after deleting all spaces and symbols, so "10" counted as a
  match for "100". v2 matches whole word sequences. Effect is small: one answer for deepseek-v4-pro, two for
  qwen3.8-max, one for the owner run.
- Choice items were analysed as 60 (owner: 48) independent answers, but each item is asked in three phrasings. v2
  uses the item as the unit (20; owner 16) and exact paired permutation tests, so the choice p-values grow.
- N = 1/T was reported as a point value even where T could be zero or negative. v2 reports T with a bootstrap CI as
  the primary number, gives N only when the CI of T is above zero, and otherwise the two-piece interval of Altman
  (1998) for reciprocal measures.
- The v1 "voided" condition removed both the owner's name and the evidence labels. v2 adds "nameless" and
  "unlabelled" (synthetic owner: all four models; owner: local model only) and keeps "voided" for H3.
- The API conditions shared with v1 were run again at temperature 0 and gave the same accuracies.
