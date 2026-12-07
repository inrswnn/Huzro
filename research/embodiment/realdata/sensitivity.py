"""Robustness check R2 (PREREG_robustness.md): H1 under changed user and channel assumptions."""
import json, os, subprocess
import numpy as np
from scipy.stats import wilcoxon
HERE = os.path.dirname(os.path.abspath(__file__)); SERVER = os.path.join(HERE, "..", "..", "..", "server")
CASES = {"main": [], "notice_0.5": ["-notice=0.5"], "lapse_0.05": ["-lapse=0.05"], "answer_2s": ["-answer=2"], "fp_0.5": ["-fp=0.5"]}
out = {}
for name, args in CASES.items():
    f = f"/tmp/sens_{name}.json"
    subprocess.run(["go", "run", "./embodiment/cmd/embreplay", "-in", os.path.join(HERE, "events"), "-out", f, "-policies", "direct,armed"] + args,
                   cwd=SERVER, check=True, capture_output=True)
    R = json.load(open(f)); d, a, c = [], [], []
    for s in R["subjects"]:
        e = json.load(open(os.path.join(HERE, "events", f"S{s['subject']:03d}.json")))
        tm, rm = e["r12"]["duration_s"] / 60, e["rest"]["duration_s"] / 60
        g = lambda p: (s["implanted click"][p]["task"]["unintended_high_per_min"] * tm + s["implanted click"][p]["rest"]["unintended_high_per_min"] * rm) / (tm + rm)
        d.append(g("direct")); a.append(g("armed")); c.append(s["implanted click"]["armed"]["task"].get("completion", 0))
    w = wilcoxon(a, d, alternative="less")
    out[name] = {"unintended_high_per_min_controller_median": round(float(np.median(a)), 4), "direct_median": round(float(np.median(d)), 4),
                 "completion_median": round(float(np.median(c)), 4), "H1_p_one_sided": float(w.pvalue), "H1_holds": bool(w.pvalue < 0.05)}
    print(name, out[name], flush=True)
json.dump(out, open(os.path.join(HERE, "sensitivity.json"), "w"), indent=1)
