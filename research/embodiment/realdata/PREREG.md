# Replay of real EEG decoder output through the embodiment safety layer: preregistration

Written on 6 December 2026, before any test-run decoding or replay. Analysis code is fixed before results are seen;
any later change is listed under Deviations with its reason.

## Question
The simulation in the paper used assumed decoder behaviour. Does the safety layer still reduce unintended
high-consequence actions, and does standby still suppress actions at rest, when the intent stream comes from a real
decoder applied to real EEG, including periods in which the person is not trying to control anything?

## Data
PhysioNet EEG Motor Movement/Imagery Dataset (Schalk et al. 2004; Goldberger et al. 2000): 64-channel EEG at 160 Hz
from 109 volunteers recorded with BCI2000. Subjects 88, 92, 100 and 104 are excluded in advance because their
recordings differ in sampling rate or run length. Runs used per subject:
- R01 and R02: one-minute baselines, eyes open and eyes closed (pure rest: every decoded command is unintended);
- R04, R08, R12: imagined opening and closing of the left (T1) or right (T2) fist, with rest (T0) between cues.
These are healthy volunteers using non-invasive EEG, not people after stroke; the test is of the safety layer's
behaviour on a real, imperfect intent stream, not of a clinical population.

## Decoder (fixed)
Per subject. Band-pass 8-30 Hz; epochs 0.5-2.5 s after each cue onset labelled rest, left or right; CSP (6 components,
Ledoit-Wolf regularisation, log-variance) and linear discriminant analysis, three classes. Trained on R04 and R08
only. Offline accuracy is measured on R12 epochs.

Asynchronous use on R12 and on R01+R02: a 2-s window slides in 0.25-s steps and the decoder gives class
probabilities. A command event is emitted when the same non-rest class is the most probable with probability at
least 0.5 in 3 consecutive windows (0.75 s dwell); its confidence is the mean probability over those windows; after an
event there is a 2-s refractory period. Left becomes a low-consequence action ("look"), right a high-consequence one
("grasp").

Ground truth on R12: an event is intended if it falls inside a cue interval of the same class (cue onset to 1 s after
cue offset); otherwise it is unintended. On R01+R02 every event is unintended.

## Replay (fixed)
Each subject's event stream is replayed, with its real timestamps, through the Go `embodiment.Controller` with its
default profile (telemetry healthy and continuous), and through two baselines: direct execution of every event, and a
confidence threshold of 0.7. The confirmation channel is simulated, because the dataset has no second channel: it
fires by itself as a Poisson process at the published rate of an implanted ECoG click detector (0.101 per minute,
sensitivity 0.978), and in a second analysis of an EEG brain switch (1.2 per minute, sensitivity 0.70). The user
confirms a pending intended action with the channel's sensitivity, notices and declines an unintended one within
0.8 s with probability 0.9 (otherwise it waits for the 5-s timeout), and says yes to it by mistake with probability
0.01. Every replay is repeated with 20 seeds for the simulated channel and averaged per subject.

For R01+R02 the controller is replayed twice: armed, and in standby (armed only by the simulated channel's own
spontaneous firings, needing two within 2 s).

## Outcomes and tests (alpha 0.05, Holm over H1 and H2)
- **H1.** Unintended high-consequence executions per minute (R12 plus R01+R02 time) are lower with the controller
  than with direct execution. One-sided Wilcoxon signed-rank test across subjects, implanted-channel analysis.
- **H2.** Unintended executions of any kind per minute in R01+R02 are lower in standby than armed. One-sided
  Wilcoxon signed-rank test across subjects, implanted-channel analysis.
- Reported without test: offline accuracy and the share of subjects above chance (binomial test against 1/3 on R12
  epochs); decoder events per minute at rest; completion of cued commands (a cued trial counts as completed if the
  cued action is executed within its window) and user inputs per completed command for each policy; all outcomes
  with the EEG-switch channel; medians, interquartile ranges and per-subject values.

## What would count against
H1 null: confirmation does not protect against a real decoder's errors. H2 null: standby does not suppress real
rest-state activations. A large completion cost (for example below half of direct execution) would mean the layer
makes the interface unusable for typical EEG decoders. All outcomes are reported.

## Deviations and clarifications (7 December 2026, written after the replay)
1. **No change to data, decoder, replay or tests.** Decoding ran in two batches because the machine restarted after
   59 subjects; the second batch used the same code and decoded every subject whose file was missing or had an error.
   All 105 subjects were decoded without error.
2. **"Controller" in H1** was implemented as the armed controller on both the R12 and the R01+R02 time (standby is not
   used in H1). This is the conservative reading: standby would only lower the controller's count further.
3. **Wilcoxon zero differences.** Subjects whose two policies gave identical rates (usually both zero) are dropped, as in
   the standard Wilcoxon procedure (scipy `zero_method="wilcox"`); the number of non-zero pairs is reported.
4. **User inputs per completed command** was computed as confirmation prompts during R12 divided by completed cued
   commands. It counts prompts raised by unintended decodes too, because the user has to answer or wait out those as
   well.

## Result (summary.json)
- Decoder: median offline accuracy 0.567 (IQR 0.500-0.700); 75% of subjects above chance; median 9.5 decoder events
  per minute at rest.
- H1 supported: unintended high-consequence executions per minute, median 2.82 (direct) vs 0.035 (controller);
  lower in 101 of 101 subjects with a difference; Holm-adjusted p = 2.7e-18. Pooled reduction 98.8%.
- H2 supported: unintended executions of any kind at rest, median 0.98/min armed vs 0 in standby (99% of subjects at
  zero); lower in 89 of 89 subjects with a difference; Holm-adjusted p = 1.3e-16.
- Completion of cued commands: median 0.533 with the controller and with direct execution (ratio 1.0), at a median of
  2.2 confirmation prompts per completed command. The "large completion cost" criterion was not met; the prompt
  burden is the main cost.
- EEG brain switch as the confirmation channel: same direction for both tests, but unintended high-consequence
  executions about 2.7 times higher than with the implanted click, completion 0.463, and 0.046 false arms per minute in
  standby.
