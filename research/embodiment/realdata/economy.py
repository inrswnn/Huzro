"""Prompt economy study (see PREREG_economy.md).

python3 economy.py tune   -> economy_dev.json  (odd subjects, 24 configurations)
python3 economy.py test C P S -> economy_test.json (even subjects, chosen configuration: cooldown, prompt_min, skip_low)
"""
import itertools
import json
import os
import subprocess
import sys

import numpy as np
from scipy.stats import wilcoxon

HERE = os.path.dirname(os.path.abspath(__file__))
SERVER = os.path.join(HERE, "..", "..", "..", "server")
EV = os.path.join(HERE, "events")


def replay(which, cooldown, promptmin, skiplow, out):
    cmd = ["go", "run", "./embodiment/cmd/embreplay", "-in", EV, "-out", out, "-subjects", which,
           "-policies", "armed,econ", f"-cooldown={cooldown}", f"-promptmin={promptmin}", f"-skiplow={str(skiplow).lower()}"]
    subprocess.run(cmd, cwd=SERVER, check=True, capture_output=True)
    return json.load(open(out))


def metrics(R, ch, pol):
    rows = {}
    for s in R["subjects"]:
        if s.get("error"):
            continue
        e = json.load(open(os.path.join(EV, f"S{s['subject']:03d}.json")))
        tm, rm, ncue = e["r12"]["duration_s"] / 60, e["rest"]["duration_s"] / 60, len(e["r12"]["cues"])
        t, r = s[ch][pol]["task"], s[ch][pol]["rest"]
        done = t.get("completion", 0.0) * ncue
        rows[s["subject"]] = {
            "uh_all": (t.get("unintended_high_per_min", 0) * tm + r.get("unintended_high_per_min", 0) * rm) / (tm + rm),
            "uany_rest": r.get("unintended_any_per_min", 0.0),
            "completion": t.get("completion", 0.0),
            "prompts_per_min": t.get("prompts_per_min", 0.0),
            "ppc": (t.get("prompts_per_min", 0.0) * tm / done) if done > 0 else np.nan,
        }
    return rows


def med(rows, k):
    return float(np.nanmedian([v[k] for v in rows.values()]))


def q(rows, k):
    x = np.array([v[k] for v in rows.values()], float)
    x = x[~np.isnan(x)]
    return {"median": round(float(np.median(x)), 4), "q1": round(float(np.percentile(x, 25)), 4),
            "q3": round(float(np.percentile(x, 75)), 4), "n": int(len(x))}


if sys.argv[1] == "tune":
    out, base = [], None
    for cd, pm, sk in itertools.product([0, 5, 10, 20], [0, 0.6, 0.7], [False, True]):
        R = replay("odd", cd, pm, sk, "/tmp/econ_dev.json")
        if base is None:
            base = metrics(R, "implanted click", "armed")
        m = metrics(R, "implanted click", "econ")
        row = {"cooldown": cd, "prompt_min": pm, "skip_low": sk, "completion": med(m, "completion"),
               "uh_all": med(m, "uh_all"), "ppc": med(m, "ppc"), "n_on": int(cd > 0) + int(pm > 0) + int(sk)}
        row["admissible"] = row["completion"] >= 0.95 * med(base, "completion") and row["uh_all"] <= med(base, "uh_all")
        out.append(row)
        print(row, flush=True)
    adm = [r for r in out if r["admissible"]]
    best = sorted(adm, key=lambda r: (r["ppc"], -r["completion"], r["n_on"]))[0]
    res = {"baseline_default_controller": {"completion": med(base, "completion"), "uh_all": med(base, "uh_all"),
                                            "ppc": med(base, "ppc")}, "grid": out, "chosen": best}
    json.dump(res, open(os.path.join(HERE, "economy_dev.json"), "w"), indent=1)
    print("chosen", best)
else:
    cd, pm, sk = float(sys.argv[2]), float(sys.argv[3]), sys.argv[4] == "true"
    R = replay("even", cd, pm, sk, os.path.join(HERE, "replay_economy_test.json"))
    res = {"config": {"cooldown": cd, "prompt_min": pm, "skip_low": sk}, "by_channel": {}}
    for ch in [c["name"] for c in R["channels"]]:
        a, b = metrics(R, ch, "armed"), metrics(R, ch, "econ")
        keys = sorted(set(a) & set(b))
        res["by_channel"][ch] = {pol: {k: q(m, k) for k in ("uh_all", "uany_rest", "completion", "prompts_per_min", "ppc")}
                                 for pol, m in (("default", a), ("economy", b))}
        if ch == "implanted click":
            pk = [k for k in keys if not (np.isnan(a[k]["ppc"]) or np.isnan(b[k]["ppc"]))]
            x, y = np.array([b[k]["ppc"] for k in pk]), np.array([a[k]["ppc"] for k in pk])
            h3 = wilcoxon(x, y, alternative="less")
            ca, cb = np.array([a[k]["completion"] for k in keys]), np.array([b[k]["completion"] for k in keys])
            h4 = wilcoxon(cb - ca + 0.05, alternative="greater")
            p3, p4 = float(h3.pvalue), float(h4.pvalue)
            adj = sorted([(p3, "H3"), (p4, "H4")])
            holm = {adj[0][1]: min(1, 2 * adj[0][0])}
            holm[adj[1][1]] = min(1, max(holm[adj[0][1]], adj[1][0]))
            res["H3_prompts_per_completed_lower"] = {"p_one_sided": p3, "p_holm": holm["H3"], "n": len(pk),
                                                     "subjects_lower": int(np.sum(x < y)), "subjects_higher": int(np.sum(x > y)),
                                                     "median_change": float(np.median(x - y)), "supported": holm["H3"] < 0.05}
            res["H4_completion_noninferior_margin_0.05"] = {"p_one_sided": p4, "p_holm": holm["H4"], "n": len(keys),
                                                            "median_change": float(np.median(cb - ca)), "supported": holm["H4"] < 0.05}
    json.dump(res, open(os.path.join(HERE, "economy_test.json"), "w"), indent=1)
    print(json.dumps({k: v for k, v in res.items() if k.startswith("H")}, indent=1))
