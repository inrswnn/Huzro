# Huzro World: reproducibility package

Code and run records for "Huzro World: Owner-Grounded Memory and Engine Revisions in a Persistent Agent Society".

- code/: engine (world.go, world_v2.go, world_v3.go), harnesses (exp_test.go = Study 1, exp3_test.go = Study 2), analysis (stats.py, stats2.py, series.py, endowment.py)
- code/sem_memories.json: relevance vectors of the owner's messages (no text)
- code/memory_facets.redacted.json: facet skills; memory text removed (private)
- results/conf: Study 1 confirmatory runs (seeds 101-105); results/sens: Study 1 sensitivity
- results/s2conf: Study 2 confirmatory runs; results/s2extra: exploratory runs
- results/tests.json, tests2.json: pre-registered test results; code*.sha256: frozen code hashes

Run one Study 2 cell:  cd code && go test -c -o exptest3 . && EXP_ENGINE=v3 EXP_MEM=semfull EXP_SEED=101 EXP_OUT=out.json ./exptest3 -test.run TestExp3 -test.timeout 0
Note: Study 1 used memory_facets.json with the private memory text; the redacted file reproduces the Skills/None cells exactly, and Full/Shuffled only in the number and tags of memories.

## Study 3 (preregistered replication)
- `PREREG_study3.md`: plan committed before any run, with the deviations added afterwards
- `results/s3conf_facets/`: the Study 3 runs used for the tests (`results/tests3.json`); `code/stats3.py`
- `results/s3conf/`: first runs, made without the facet file (kept as a record; `results/tests3_nofacets.json`)
- Since Study 3, `exp3_test.go` falls back to `memory_facets.redacted.json` and stops if no facets can be read. With
  the facet file present, Study 2's stored runs reproduce exactly (checked for seed 101, v3/none and v3/skills).
