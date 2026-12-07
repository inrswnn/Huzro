# Prompt economy: preregistration

Written on 7 December 2026, after the main replay (`PREREG.md`, `summary.json`) and before any replay with the new
settings. The main replay found the cost of the safety layer to be effort: a median of 2.2 confirmation prompts per
completed command. This study asks whether prompts can be cut without weakening safety.

## Settings (new, off by default in `embodiment.Profile`)
- `decline_cooldown_sec`: after the user declines a prompt for an action, or it times out, new decodes of that action
  are dropped (the user is asked to repeat) for this long.
- `prompt_min_confidence`: a decode that would need a prompt is dropped below this confidence.
- `skip_low_confidence_prompts`: a low-consequence decode below `confirm_below` (0.8) is dropped instead of prompted.

None of them lets any action run without the confirmation it needs under the default profile; they only remove
prompts. They can lower completion, because a dropped decode might have been intended.

## Split
Development set: odd-numbered subjects of the 105 analysed (53). Test set: even-numbered subjects (52). The test set is
not replayed with any economy setting until the configuration below is chosen and written into this file.

## Grid and selection rule (development set, implanted-click channel, armed controller, 20 seeds)
- cooldown in {0, 5, 10, 20} s; prompt_min_confidence in {0, 0.6, 0.7}; skip_low_confidence_prompts in {false, true}
  (24 configurations, including the default).
- Admissible: median completion of cued commands at least 0.95 times the default controller's, and median unintended
  high-consequence executions per minute (imagery and rest time) not higher than the default controller's.
- Chosen: the admissible configuration with the lowest median prompts per completed command; ties broken by higher
  completion, then by the smaller change from the default (fewer settings switched on).

## Hypotheses on the test set (alpha 0.05, Holm over H3 and H4)
- **H3.** Prompts per completed command are lower with the chosen configuration than with the default controller.
  One-sided Wilcoxon signed-rank test across subjects.
- **H4 (non-inferiority).** Completion with the chosen configuration is not lower than the default controller's by
  more than 0.05 (absolute). One-sided Wilcoxon signed-rank test of (chosen - default + 0.05) > 0.
- Reported without test: unintended high-consequence executions per minute, unintended actions at rest, completion,
  prompts per minute, with the EEG-switch channel as well.

## Result on the development set (7 December 2026, `economy_dev.json`)
No configuration was admissible. Every setting that removed prompts also removed completed commands by more than 5%:
the default controller completed a median 0.53 of cued commands at 2.15 prompts per completed command; the setting
with the fewest prompts (cooldown 20 s, prompt threshold 0.7, low-consequence prompts skipped) needed 1.17 prompts per
completed command but completed only 0.22. Skipping low-confidence low-consequence prompts alone cut completion to
0.40, because many intended "look" commands were decoded with confidence between 0.5 and 0.8 and reached the user only
through a prompt. Unintended high-consequence executions fell with most settings (0.035 to 0.012 per minute).

By the preregistered rule the default configuration is chosen, so H3 and H4 would compare the default with itself and
were not tested. The test set (even subjects) has not been replayed with any economy setting and stays available for a
later, separately preregistered test.

Interpretation: with this decoder, prompts carry intended commands, not only errors; gating at the controller trades
prompts for completed commands almost one for one. The burden has to be lowered upstream (a more accurate decoder, an
error-related-potential veto, or a cheaper confirmation gesture), not by the safety layer dropping prompts. The
settings remain in the code, off by default, for users who prefer fewer prompts over completion.

## Deviations
None.
