"""Preregistered analysis of the real-EEG replay (see PREREG.md).

python3 analyze.py events replay.json summary.json
"""
import json
import os
import sys

import numpy as np
from scipy.stats import wilcoxon

ev_dir, replay, out = sys.argv[1], sys.argv[2], sys.argv[3]
R = json.load(open(replay))
CH = [c["name"] for c in R["channels"]]


def q(xs):
    xs = np.asarray(xs, float)
    return {"median": round(float(np.median(xs)), 4), "q1": round(float(np.percentile(xs, 25)), 4),
            "q3": round(float(np.percentile(xs, 75)), 4), "mean": round(float(xs.mean()), 4), "n": int(len(xs))}


def holm(ps):
    order = sorted(range(len(ps)), key=lambda i: ps[i])
    adj, run = [0.0] * len(ps), 0.0
    for k, i in enumerate(order):
        run = max(run, min(1.0, (len(ps) - k) * ps[i]))
        adj[i] = run
    return adj


rows, errors = [], []
for s in R["subjects"]:
    if "error" in s and s["error"]:
        errors.append({"subject": s["subject"], "error": s["error"]})
        continue
    e = json.load(open(os.path.join(ev_dir, f"S{s['subject']:03d}.json")))
    tmin, rmin = e["r12"]["duration_s"] / 60, e["rest"]["duration_s"] / 60
    ncue = len(e["r12"]["cues"])
    row = {"subject": s["subject"], "acc": s["offline_accuracy"], "p": s["p_above_chance"],
           "ev_rest": s["decoder_events_per_min_rest"], "ev_r12": s["decoder_events_per_min_r12"]}
    for ch in CH:
        d = s[ch]
        for pol in ("direct", "threshold", "armed"):
            t, r = d[pol]["task"], d[pol]["rest"]
            row[(ch, pol, "uh_all")] = (t["unintended_high_per_min"] * tmin + r["unintended_high_per_min"] * rmin) / (tmin + rmin)
            row[(ch, pol, "uany_rest")] = r["unintended_any_per_min"]
            row[(ch, pol, "completion")] = t.get("completion", 0.0)
            done = t.get("completion", 0.0) * ncue
            row[(ch, pol, "prompts_per_completed")] = (t.get("prompts_per_min", 0.0) * tmin / done) if done > 0 else None
        row[(ch, "standby", "uany_rest")] = d["standby"]["rest"]["unintended_any_per_min"]
        row[(ch, "standby", "false_arms_rest")] = d["standby"]["rest"].get("false_arms_per_min", 0.0)
    rows.append(row)


def col(ch, pol, k):
    return [r[(ch, pol, k)] for r in rows if r[(ch, pol, k)] is not None]


def test(a, b):
    a, b = np.asarray(a), np.asarray(b)
    nz = int(np.sum(a - b != 0))
    if nz == 0:
        return {"p_one_sided": 1.0, "nonzero_pairs": 0}
    w = wilcoxon(a, b, alternative="less")
    return {"W": float(w.statistic), "p_one_sided": float(w.pvalue), "nonzero_pairs": nz,
            "subjects_lower": int(np.sum(a < b)), "subjects_higher": int(np.sum(a > b))}


imp = CH[0]
h1 = test(col(imp, "armed", "uh_all"), col(imp, "direct", "uh_all"))
h2 = test(col(imp, "standby", "uany_rest"), col(imp, "armed", "uany_rest"))
adj = holm([h1["p_one_sided"], h2["p_one_sided"]])
h1["p_holm"], h2["p_holm"] = adj
h1["supported"], h2["supported"] = adj[0] < 0.05, adj[1] < 0.05

acc = [r["acc"] for r in rows]
summary = {
    "n_subjects_analysed": len(rows), "errors": errors,
    "decoder": {"offline_accuracy": q(acc), "share_above_chance_p05": round(float(np.mean([r["p"] < 0.05 for r in rows])), 4),
                "events_per_min_rest": q([r["ev_rest"] for r in rows]), "events_per_min_r12": q([r["ev_r12"] for r in rows])},
    "H1_unintended_high_per_min_controller_lt_direct": h1,
    "H2_unintended_any_per_min_rest_standby_lt_armed": h2,
    "by_channel": {},
}
for ch in CH:
    b = {}
    for pol in ("direct", "threshold", "armed"):
        b[pol] = {"unintended_high_per_min_all": q(col(ch, pol, "uh_all")),
                  "unintended_any_per_min_rest": q(col(ch, pol, "uany_rest")),
                  "completion_of_cued_commands": q(col(ch, pol, "completion")),
                  "prompts_per_completed_command": q(col(ch, pol, "prompts_per_completed")) if col(ch, pol, "prompts_per_completed") else None}
    b["standby"] = {"unintended_any_per_min_rest": q(col(ch, "standby", "uany_rest")),
                    "false_arms_per_min_rest": q(col(ch, "standby", "false_arms_rest"))}
    if ch != imp:
        b["H1_same_test"] = test(col(ch, "armed", "uh_all"), col(ch, "direct", "uh_all"))
        b["H2_same_test"] = test(col(ch, "standby", "uany_rest"), col(ch, "armed", "uany_rest"))
    summary["by_channel"][ch] = b
# completion cost relative to direct execution (preregistered "large cost" criterion: below half)
summary["completion_ratio_armed_vs_direct_implanted"] = round(
    float(np.median(col(imp, "armed", "completion")) / max(1e-9, np.median(col(imp, "direct", "completion")))), 4)
json.dump(summary, open(out, "w"), indent=1)
print(json.dumps({k: summary[k] for k in ("n_subjects_analysed", "decoder", "H1_unintended_high_per_min_controller_lt_direct",
                                          "H2_unintended_any_per_min_rest_standby_lt_armed",
                                          "completion_ratio_armed_vs_direct_implanted")}, indent=1))
