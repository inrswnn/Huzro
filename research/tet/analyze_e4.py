"""E4 analysis as preregistered. python3 analyze_e4.py results/e4_*.json > results/e4_summary.json"""
import json
import sys

import numpy as np
from scipy.stats import wilcoxon

out = []
for p in sys.argv[1:]:
    r = json.load(open(p))
    by = {}
    for x in r["runs"]:
        by.setdefault(x["cond"], {})[x["seed"]] = x
    seeds = sorted(set(by["identical"]) & set(by["different"]))
    d_id = [by["identical"][s]["divergence"] for s in seeds]
    d_df = [by["different"][s]["divergence"] for s in seeds]
    diff = np.array(d_df) - np.array(d_id)
    out.append({
        "model": r["model"], "seeds": len(seeds),
        "divergence_identical": float(np.mean(d_id)), "divergence_different": float(np.mean(d_df)),
        "divergence_shared": float(np.mean([x["divergence"] for x in by["shared"].values()])),
        "different_gt_identical_seeds": int((diff > 0).sum()),
        "p_one_sided": float(wilcoxon(d_df, d_id, alternative="greater").pvalue) if diff.any() else 1.0,
        "memory_word_distance": {c: float(np.mean([x["memory_word_distance"] for x in by[c].values()])) for c in by},
        "leak_after_edit": {c: float(np.mean([x["leak_after_edit"] for x in by[c].values()])) for c in by},
    })
print(json.dumps(out, indent=1))
