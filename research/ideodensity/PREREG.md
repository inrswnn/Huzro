# Idea density, Part 1: preregistration

Written and committed before any run. The terms (idom, idea, voidance, nucleation) and the idea of measuring
density by definitions rather than word count are Johnathan Marquis's, from his Marquisian Ideonomy. Only the way
they are turned into measurements here is ours, and it may differ from what he means.

## Setting
- Materials: `materials.py` (seed 20261205) builds 40 invented animal concepts with nine binary features (idoms),
  40 nucleation items and 40 "blue bog" items. Invented words are filtered against an English word list, so a model
  cannot know their meaning in advance. `materials.json` is committed with this file.
- Reader: a local chat model given a lexicon and one sentence, answering yes/no probes. The answer is the
  normalised probability of Yes against No; a probe is correct if that probability is above 0.5 in the right direction.
- Primary model: Qwen2.5-1.5B-Instruct. Secondary (replication, same tests): Qwen2.5-0.5B-Instruct. bf16 on CPU,
  greedy decoding for generation.

## Hypotheses (alpha 0.05, Holm across H1-H4 within each model)
- **H1 (definitional density).** With the sentence held fixed, accuracy over all nine probes rises with the number of
  idoms in the concept's definition: def1 < def3 < def9. Page's trend test over 40 concepts.
  Secondary, two-sided, reported: on the three defined features, recall when they sit in the definition (def3)
  against when the sentence states them (inline3).
- **H2 (voidance cost).** When the concept's word is forbidden and the model restates the sentence for a reader with
  no lexicon, the restatement grows with the definition: words(def1) < words(def3) < words(def9). Page's trend test
  over 20 concepts. Reported: share of restatements that obey the rule, and recall of the defined features by a reader
  without the lexicon, in full and when cut to the original sentence's word count.
- **H3 (nucleation).** A coined term standing for a seven-word phrase carries the phrase's features only for a reader
  who has its definition: accuracy(coined with definition) > accuracy(coined without). One-sided Wilcoxon over
  40 items. Reported: coined with definition minus original phrase.
- **H4 (idom vs standalone idea).** "All the X were big" with X defined as always blue, against "All the blue X were
  big" with X undefined. Probe on a new X found elsewhere: P(yes, it has the colour) is higher in the idom version.
  One-sided Wilcoxon over 40 items. Reported: the probe about the same X, which both versions should answer yes.

## What would count against
- H1 flat: the reader does not use definitions, so definitional density does not change what is recoverable.
- H2 flat: forbidding a concept costs no words in proportion to what it carried.
- H3 null: a coined term carries meaning without its definition (or none with it).
- H4 null: the two encodings behave the same, so the idom/idea distinction is not visible in behaviour.
All outcomes are reported, including nulls.

## Deviations
None yet. Any change after the first run is listed here with its reason.

## Extension added after the first local run (before any API run)
The first run (Qwen2.5-1.5B-Instruct) finished before this was written; its results had been looked at for H1 only.
Three larger models are added as further replications, run through an OpenAI-compatible router: gpt-6.1-sol,
deepseek-v4-pro and qwen3.8-max. An API returns text, not token probabilities, so for these models each probe is
answered as text at temperature 0 and scored 1 (Yes), 0 (No) or 0.5 (neither). The tests, items and thresholds are
unchanged. Claude models are not used as subjects, because a Claude model helped design the tests.
The local 0.5B replication is kept and runs last.
Revision before the API runs started producing results: the router limits each key to 60 requests a minute, so for
API models all probes about one context are asked in a single call as a numbered list and parsed line by line. Local
models still score each probe separately.

## Corrections after the runs (6 Dec 2026)
- Probes allowed only Yes or No. A feature the lexicon never mentions has no right answer for the reader, but was
  scored correct whenever the reader said No and the hidden value was No (54% of H1 probes, 46% of H3 probes). That
  inflated "none" (about 0.54) and "coined without definition" (about 0.46), and made three API models' counts
  identical. `analyze_v2.py` rescores v1 runs with Youden's J (no-information reader = 0), and `run_v2.py` reran the
  three API models with Yes / No / Unknown, counting a feature as carried only when stated correctly.
- In v1 scoring an unparsed API answer (0.5) counted as a correct No; no unparsed answers occurred, so no number changed.
- Local models were first reported only with J rescoring. On 7 December 2026 they were rerun with Yes / No / Unknown
  (`run_v2_local.py`: argmax over the summed probabilities of the yes, no and unknown token groups; class
  probabilities stored). The 0.5B run was interrupted by a machine restart after H4 and resumed for H2 with the same
  code; finished hypotheses were kept. Result: Qwen2.5-0.5B answered Unknown to 99.5% of 3520 probes (mean
  probabilities yes 0.016, no 0.037, unknown 0.947), so it carries nothing in any condition. This is a floor effect of
  the answer format at this size, not evidence about idea density; the 0.5B v2 run is reported but not interpreted.
- Qwen2.5-1.5B (v2, same day) answered Unknown to 73% of probes and carried defined features: H1 supported (def9
  carries 5.75 of 9 features, 95% CI 5.35-6.15; Holm p = 2e-18; it guessed on 12-18% of undefined features, at 46%
  accuracy), H2 supported (Holm p = 7e-13; rule followed 98%), H3 supported (coined term with definition 0.54 vs
  original 0.14; Holm p = 3e-8), H4 not supported (p = 0.072). `summary_v2.json` now holds all five v2 runs.
