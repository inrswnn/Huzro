# Night replay on real sleep EEG: preregistration

Written on 7 December 2026, before any sleep recording was decoded. The paper's night test used one published rate
(245 spurious decodes per hour, Leinders et al. 2026) in a simulation. Here a real decoder is run over real whole-night
EEG, and its output is replayed through the controller armed and in standby.

## Data
- Training: PhysioNet EEGMMIDB (the same 105 subjects as `PREREG.md`), runs R04 and R08 (imagined left/right fist and
  rest). Two bipolar derivations are formed from the 64 channels to match the sleep recordings: Fpz-Cz and Pz-Oz;
  resampled from 160 to 100 Hz.
- Night: PhysioNet Sleep-EDF Expanded, sleep-cassette study, first night of subjects 0-19 (healthy volunteers; ages in the dataset's
  subject table), channels EEG Fpz-Cz and EEG Pz-Oz at 100 Hz. Only the sleep period is used: from the first to the last
  30-s epoch scored as a sleep stage in the hypnogram.

## Decoder (fixed)
One subject-independent decoder trained on all 105 EEGMMIDB subjects: band-pass filter bank (8-12, 12-16, 16-20,
20-24, 24-30 Hz), log-variance per band and derivation (10 features) over 2-s windows (epochs 0.5-2.5 s after cue
onset), features standardised per recording (mean and SD over that recording's windows), shrinkage LDA, three classes
(rest, left, right). Its accuracy is estimated by 5-fold cross-validation grouped by subject. It is then applied to
each night with the asynchronous rule of `PREREG.md` (2-s window, 0.25-s step, 3 windows at p >= 0.5, 2-s refractory;
left = look, right = grasp). Every command at night is unintended.

## Replay
Each night's commands are replayed through the controller armed (no auto-standby) and in standby (two confirmations
within 2 s to arm), with the simulated confirmation channels of `PREREG.md` (implanted click 0.101/min; EEG switch
1.2/min), 10 seeds per night.

## Outcomes and test
- **H5.** Unintended executions per night (any action) are lower in standby than armed. One-sided Wilcoxon signed-rank
  test across nights, implanted-click channel, alpha 0.05.
- Reported: decoder cross-validated accuracy; decoder commands per hour of sleep (compared descriptively with 245/h);
  unintended actions and high-consequence actions per night armed and in standby; false arms per night; for both
  channels.

## Limits stated in advance
The decoder is trained on other people, on scalp EEG and on two derivations chosen for compatibility, so its commands
at night are spurious by construction; the test is of the layer, not of a night-capable decoder. Per-recording
standardisation uses the whole recording (not causal). Healthy sleepers, not patients.

## Results (7 December 2026, `summary_night.json`)
- Decoder: grouped 5-fold cross-validated accuracy 0.512 against a majority-class share of 0.500, i.e. close to chance,
  as expected for two frontal-parietal derivations and a subject-independent model.
- Over 20 nights (150.7 h of sleep, median 7.4 h) it emitted 15 commands in total (median 0 per hour, maximum 0.6 per
  hour; commands in 7 nights), three orders of magnitude below the 245 per hour reported for an implanted daytime
  decoder at night.
- Armed, the controller executed a mean of 0.008 actions per night with the implanted click (0.027 with the EEG
  switch); in standby, none.
- **H5 not supported** with the implanted click (only 2 nights differed; p = 0.09). The test had almost nothing to
  test, because this decoder seldom produced a command at night; it is not evidence that standby fails.
- False arming in standby: median 0.10 per night with the implanted click, but 20.5 per night with the EEG switch.
  With an EEG switch the body would be armed about 20 times a night; it executed nothing only because the decoder
  stayed quiet.

Interpretation: how often a decoder fires during sleep differs by orders of magnitude between decoders, so every
decoder must be tested at night before night use; and an EEG switch is not an adequate arming channel at night, as
the simulation also found.

## Deviations
None (the downloads ran in two parallel processes; no change to decoder, replay or test).
