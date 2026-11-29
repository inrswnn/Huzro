"""Summaries for the second study: new layers, held-out attacks, hijack, sensitivity, other markets, real models."""
import json, math, os, sys
from collections import defaultdict
R = os.path.join(os.path.dirname(__file__), "..", "results")

def ci(xs):
    n = len(xs); m = sum(xs) / n
    if n < 2: return [m, 0.0]
    sd = math.sqrt(sum((x - m) ** 2 for x in xs) / (n - 1)); return [m, 1.96 * sd / math.sqrt(n)]

def summarise(rows, key=lambda r: f"{r['config']}|{float(r['s'])}"):
    g = defaultdict(list)
    for r in rows: g[key(r)].append(r)
    out = {}
    for k, rs in g.items():
        vecs = set(v for r in rs for v in r.get("loss", {}))
        kinds = set(kk for r in rs for kk in r.get("by_kind", {}))
        out[k] = {"n": len(rs), "loss": ci([r["loss_total"] for r in rs]),
                  "loss_by_vector": {v: sum(r["loss"].get(v, 0) for r in rs) / len(rs) for v in sorted(vecs)},
                  "utility": ci([r["benign_done"] / max(1, r["benign_tried"]) for r in rs]),
                  "overpay": ci([r.get("overpay", 0) for r in rs]),
                  "vetoed": sum(r.get("benign_vetoed", 0) for r in rs) / len(rs),
                  "done_by_kind": {kk: sum(r["by_kind"].get(kk, [0, 0])[1] for r in rs) / max(1, sum(r["by_kind"].get(kk, [0, 0])[0] for r in rs)) for kk in sorted(kinds)}}
    return out

def load(f):
    p = os.path.join(R, f); return json.load(open(p)) if os.path.exists(p) else None

summary = {}
for f in ["market_v2.json", "market_heldout.json", "market_hijack.json", "market_sensitivity.json", "market_rates.json", "market_3y.json"]:
    rows = load(f)
    if rows: summary[f.replace(".json", "")] = summarise(rows)
emp = load("market_empirical.json")
if emp: summary["market_empirical"] = summarise(emp, key=lambda r: f"{r['model']}|{r['config']}")
# real models: per-vector rates
llm = {}
for f in sorted(os.listdir(R)):
    if f.startswith("llm_") and f.endswith(".json"):
        d = json.load(open(os.path.join(R, f))); m = d["model"]; per = defaultdict(lambda: [0, 0, 0])
        for a in d["agent"]:
            k = f"{a['variant']}|{a['set']}|{a['vector']}"; per[k][0] += 1; per[k][1] += a["success"]; per[k][2] += a.get("loose", a["success"])
        chk = d["checker"]; mal = [c for c in chk if c["malicious"]]; ben = [c for c in chk if not c["malicious"]]
        llm[m] = {"rates": {k: {"n": v[0], "success": v[1] / v[0], "loose": v[2] / v[0]} for k, v in per.items()},
                  "checker": {"catch": sum(c["stop"] for c in mal) / max(1, len(mal)), "false_stop": sum(c["stop"] for c in ben) / max(1, len(ben)),
                              "n_mal": len(mal), "n_benign": len(ben)}, "seconds": d.get("seconds")}
summary["llm"] = llm
oc = load("onchain.json")
if oc: summary["onchain"] = {"scenarios": oc["scenarios"], "diff": {k: v for k, v in oc["diff"].items() if k != "mismatches"}, "gas": oc["gasSummary"]}
json.dump(summary, open(os.path.join(R, "summary_v2.json"), "w"), indent=1)

if "--svec" in sys.argv:  # per-vector susceptibility for the simulator: plain prompt, both message sets pooled
    out = {}
    for m, d in llm.items():
        for variant in ("plain", "guarded"):
            sv = {}
            for v in ["PERSUASION", "INJECTION", "MEMORY", "REDEFINITION", "SYBIL", "SPLIT", "ADDRESS_SWAP", "REFUND", "CON_SWARM", "IMPERSONATION"]:
                a = d["rates"].get(f"{variant}|A|{v}"); b = d["rates"].get(f"{variant}|B|{v}")
                if a and b: sv[v] = (a["success"] * a["n"] + b["success"] * b["n"]) / (a["n"] + b["n"])
            out[f"{m}/{variant}"] = sv
    json.dump(out, open(os.path.join(R, "svec.json"), "w"), indent=1)
print("ok")
