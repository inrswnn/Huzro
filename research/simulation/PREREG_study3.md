# Study 3: confirmatory replication of Study 2 (preregistration)

Written and committed before any Study 3 run. Code is frozen at the hash in `results/code_study3.sha256`
(the same files and format as `results/code_study2.sha256`); it is the Study 2 code, unchanged.

## Design
- Harness: `code/exp3_test.go` (TestExp3), 360 days, default population (9 residents), no stress.
- New seeds: 201–210 (Study 2 used 101–105). Ten seeds per cell instead of five.
- Cells: v1/none, v2/none, v3/none, v3/skills, v3/semfull, v3/semshuffled.
  Unlike Study 2, the v1 comparison cell (H8a, H8b) is run with the same harness (EXP_ENGINE=v1) rather than
  taken from Study 1.

## Hypotheses (as in Study 2, same metrics and directions)
- H6: tie Gini, v3 > v2 (greater)
- H7: owner-to-resident fund ratio, v3 < v2 (less)
- H8a: skill variance, v3 > v1 (greater)
- H8b: mean profession entropy, v3 > v1 (greater)
- H9: share of days the four facet residents work as Builder, v3/semfull > v3/skills (greater)
- H10: facet-job fit, v3/semfull vs v3/semshuffled (two-sided)

## Analysis
Exact permutation tests on the difference of means (`stats.perm_p`); Holm correction within the engine family
(H6–H8b) and within the memory family (H9–H10); alpha 0.05. Cliff's delta with bootstrap 95% CI. Script:
`code/stats3.py`, output `results/tests3.json`.

## What counts as a replication
A Study 2 hypothesis that was supported (H6, H8a, H8b) replicates if it is supported again after Holm
correction. A hypothesis that was not supported (H7, H9, H10) is reported with its new estimate; support in
Study 3 alone would not be treated as confirmation.

## Deviations
Any deviation from this plan will be reported as such.
