# Robustness checks: preregistration

Written on 7 December 2026, after the main replay and before running either check. A second public motor-imagery
dataset (BCI Competition IV 2a, BNCI Horizon) could not be downloaded from the analysis machine, so robustness is
checked on the same data with a different decoder, and against the assumed user parameters.

## R1. A different decoder
Same subjects, runs, windows, event rule, replay and analysis as `PREREG.md`, but the decoder is Riemannian:
covariance matrices (OAS shrinkage), tangent-space projection, logistic regression (C = 1), three classes, trained on
R04 and R08 (pyriemann). Output in `events_riemann/`, `replay_riemann.json`, `summary_riemann.json`.
Question: do H1 and H2 hold, with the same tests and Holm correction, for a decoder that errs differently? Also
reported: offline accuracy, events per minute at rest, completion, prompts per completed command.

## R2. Assumed user parameters
On the main replay's event streams (CSP decoder), with the implanted-click channel, repeat the H1 comparison
(controller vs direct) after changing one assumption at a time:
- the user notices and declines an unintended prompt with probability 0.5 instead of 0.9;
- the user says yes to an unintended prompt by mistake with probability 0.05 instead of 0.01;
- the user answers after 2 s instead of 0.8 s;
- the confirmation channel's spontaneous firings are 0.5 per minute instead of 0.101.
Reported: median unintended high-consequence executions per minute and completion under each change, and the
one-sided Wilcoxon test of H1. H1 is considered robust if it holds (p < 0.05) under every change.

## Results (7 December 2026)
**R1 (`summary_riemann.json`).** The Riemannian decoder was more accurate offline (median 0.600, IQR 0.533-0.667;
above chance in 93% of subjects) and far quieter at rest (median 1.4 commands per minute against 9.5), but completed
fewer cued commands (median 0.267 with direct execution). H1 held: unintended high-consequence executions lower with
the controller in all 75 subjects with a difference (Holm p = 5.3e-14). H2 held: lower in standby in all 50 subjects
with a difference (Holm p = 3.3e-10). The controller kept 97.5% of direct execution's completion, at a median of 2.05
prompts per completed command, close to the CSP decoder's 2.2.

**R2 (`sensitivity.json`).** H1 held under every change (all p < 1e-17). Median unintended high-consequence
executions per minute with the controller: 0.035 (main), 0.047 (notice 0.5), 0.152 (mistaken yes 0.05), 0.035 (answer
after 2 s), 0.059 (channel 0.5/min); direct execution 2.82. Completion fell from 0.533 to 0.467 when answers took 2 s.
The residual risk is driven mostly by mistaken confirmations: it scales with the lapse rate.

## Deviations
None.
