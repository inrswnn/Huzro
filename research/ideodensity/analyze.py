"""Part 1 analysis, fixed before any run. python3 analyze.py results_<model>.json [...] > summary.json"""
import json
import sys

import numpy as np
from scipy.stats import page_trend_test, wilcoxon

from materials import DIMS


def acc(p_yes, truths):
    return float(np.mean([(p > 0.5) == bool(t) for p, t in zip(p_yes, truths)]))


def holm(ps):
    order = sorted(range(len(ps)), key=lambda i: ps[i])
    adj, run = [0.0] * len(ps), 0.0
    for r, i in enumerate(order):
        run = max(run, min(1.0, (len(ps) - r) * ps[i]))
        adj[i] = run
    return adj


def boot_ci(x, n=5000, seed=1):
    rng = np.random.default_rng(seed)
    x = np.asarray(x, float)
    b = [rng.choice(x, len(x)).mean() for _ in range(n)]
    return [float(np.percentile(b, 2.5)), float(np.percentile(b, 97.5))]


def one(path, mats):
    r = json.load(open(path))
    con = {c["term"]: c for c in mats["concepts"]}
    nuc = {c["term"]: c for c in mats["nucleation"]}
    out = {"model": r["model"]}

    # H1: accuracy over all nine probes, def1 < def3 < def9 (Page's trend test over 40 concepts)
    rows = []
    defined3, inline3 = [], []
    for row in r["h1"]:
        c = con[row["term"]]
        t = [p["truth"] for p in c["probes"]]
        rows.append([acc(row[k]["p_yes"], t) for k in ("def1", "def3", "def9")])
        first3 = c["order"][:3]
        defined3.append(np.mean([(row["def3"]["p_yes"][d] > 0.5) == bool(t[d]) for d in first3]))
        inline3.append(np.mean([(row["inline3"]["p_yes"][d] > 0.5) == bool(t[d]) for d in first3]))
    rows = np.array(rows)
    none = [acc(row["none"]["p_yes"], [p["truth"] for p in con[row["term"]]["probes"]]) for row in r["h1"]]
    out["h1"] = {"acc_none": float(np.mean(none)), "acc_def1": float(rows[:, 0].mean()),
                 "acc_def3": float(rows[:, 1].mean()), "acc_def9": float(rows[:, 2].mean()),
                 "acc_def9_ci": boot_ci(rows[:, 2]),
                 "p": float(page_trend_test(rows).pvalue),
                 "secondary_def3_vs_inline3_on_defined_dims": {
                     "def3": float(np.mean(defined3)), "inline3": float(np.mean(inline3)),
                     "p_two_sided": float(wilcoxon(defined3, inline3, zero_method="zsplit").pvalue) if any(a != b for a, b in zip(defined3, inline3)) else 1.0},
                 "sentence_words": {"base": float(np.mean([x["def3"]["sentence_words"] for x in r["h1"]])),
                                    "inline3": float(np.mean([x["inline3"]["sentence_words"] for x in r["h1"]]))}}

    # H2: words in the voided restatement rise def1 < def3 < def9 (Page); recall under the cap reported
    w, comp, full, cap = [], [], {1: [], 3: [], 9: []}, {1: [], 3: [], 9: []}
    for row in r["h2"]:
        c = con[row["term"]]
        t = [p["truth"] for p in c["probes"]]
        w.append([row[f"def{k}"]["words"] for k in (1, 3, 9)])
        for k in (1, 3, 9):
            comp.append(not row[f"def{k}"]["term_used"])
            dd = c["order"][:k]
            full[k].append(np.mean([(row[f"def{k}"]["p_yes_full"][d] > 0.5) == bool(t[d]) for d in dd]))
            cap[k].append(np.mean([(row[f"def{k}"]["p_yes_cap"][d] > 0.5) == bool(t[d]) for d in dd]))
    w = np.array(w, float)
    out["h2"] = {"words_def1": float(w[:, 0].mean()), "words_def3": float(w[:, 1].mean()), "words_def9": float(w[:, 2].mean()),
                 "base_words": float(np.mean([x["base_words"] for x in r["h2"]])),
                 "p": float(page_trend_test(w).pvalue), "rule_followed": float(np.mean(comp)),
                 "defined_idoms_recovered_full": {k: float(np.mean(v)) for k, v in full.items()},
                 "defined_idoms_recovered_capped": {k: float(np.mean(v)) for k, v in cap.items()}}

    # H3: coined term with definition > coined term without (one-sided Wilcoxon over 40 items)
    a = {k: [] for k in ("original", "coined_def", "coined_nodef")}
    for row in r["h3"]:
        t = [p["truth"] for p in nuc[row["term"]]["probes"]]
        for k in a:
            a[k].append(acc(row[k]["p_yes"], t))
    d = np.array(a["coined_def"]) - np.array(a["coined_nodef"])
    out["h3"] = {k: float(np.mean(v)) for k, v in a.items()}
    out["h3"]["p"] = float(wilcoxon(a["coined_def"], a["coined_nodef"], alternative="greater", zero_method="zsplit").pvalue) if d.any() else 1.0
    out["h3"]["words_saved_per_use"] = 6
    od = np.array(a["coined_def"]) - np.array(a["original"])
    out["h3"]["secondary_coined_def_minus_original"] = float(od.mean())

    # H4: P(yes) that a new bog has the colour: idom > standalone (one-sided Wilcoxon over 40 items)
    pi = [row["idom"]["p_yes"][1] for row in r["h4"]]
    ps = [row["standalone"]["p_yes"][1] for row in r["h4"]]
    out["h4"] = {"new_item_p_yes_idom": float(np.mean(pi)), "new_item_p_yes_standalone": float(np.mean(ps)),
                 "same_items_p_yes_idom": float(np.mean([row["idom"]["p_yes"][0] for row in r["h4"]])),
                 "same_items_p_yes_standalone": float(np.mean([row["standalone"]["p_yes"][0] for row in r["h4"]])),
                 "p": float(wilcoxon(pi, ps, alternative="greater").pvalue)}

    adj = holm([out[h]["p"] for h in ("h1", "h2", "h3", "h4")])
    for h, p in zip(("h1", "h2", "h3", "h4"), adj):
        out[h]["p_holm"] = p
    return out


if __name__ == "__main__":
    mats = json.load(open("materials.json"))
    print(json.dumps([one(p, mats) for p in sys.argv[1:]], indent=1))
