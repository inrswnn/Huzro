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

## Deviations (added after the runs)
1. **Missing facet file.** The harness reads `code/memory_facets.json`; the released package contained only
   `memory_facets.redacted.json`, and the harness ignores a missing file without an error. The facet file sets the
   owner's skills in every condition and the facet residents' skills in the memory conditions. The first 60 runs
   (`results/s3conf/`) were therefore made without it: v3/skills came out identical to v3/none, and the owner had no
   skills. They are kept as a record of the error.
2. **Rerun with the file.** `memory_facets.json` was copied from the redacted file (no code change; same code hash) and
   all 60 runs were repeated into `results/s3conf_facets/`. With the file present, re-running Study 2's v3/none and
   v3/skills for seed 101 reproduces the stored Study 2 runs exactly. The tests in `results/tests3.json` use
   `results/s3conf_facets/` only.
3. The analysis of the erroneous runs is reported as well (`results/tests3_nofacets.json`), as a check of how much the
   engine results depend on the owner's skills.
