"""Part 1 analysis, v2 (6 Dec 2026). python3 analyze_v2.py results_*.json > summary_v2.json

For v2 runs (Yes / No / Unknown) a feature is "carried" only when the reader states it correctly; Unknown and
unparsed answers carry nothing. Definite answers about features the context never gives are counted as guesses.
For v1 runs (Yes / No only) the bias-free rescoring is Youden's J = hit rate + correct-rejection rate - 1, pooled over
concepts with a bootstrap CI: a reader that says No to everything scores 0, not 54%.
"""
import json
import sys

import numpy as np
from scipy.stats import page_trend_test, wilcoxon


def holm(ps):
    order = sorted(range(len(ps)), key=lambda i: ps[i])
    adj, run = [0.0] * len(ps), 0.0
    for r, i in enumerate(order):
        run = max(run, min(1.0, (len(ps) - r) * ps[i]))
        adj[i] = run
    return adj


def boot(x, n=5000, seed=1, f=np.mean):
    rng = np.random.default_rng(seed)
    x = np.asarray(x, float)
    b = [f(x[rng.integers(0, len(x), len(x))]) for _ in range(n)]
    return [float(np.percentile(b, 2.5)), float(np.percentile(b, 97.5))]


def wil(a, b, alt):
    d = np.asarray(a, float) - np.asarray(b, float)
    return float(wilcoxon(a, b, alternative=alt, zero_method="zsplit").pvalue) if d.any() else 1.0


def defined(c, cond):
    k = {"none": 0, "def1": 1, "def3": 3, "def9": 9, "inline3": 3}[cond]
    return set(c["order"][:k])


def v2(r, mats):
    con = {c["term"]: c for c in mats["concepts"]}
    nuc = {c["term"]: c for c in mats["nucleation"]}
    out = {"model": r["model"], "scoring": "v2: Yes/No/Unknown"}
    unparsed = 0

    def carried(ans, truth, dims):
        nonlocal unparsed
        unparsed += sum(a == "?" for a in ans)
        return sum(1 for d in dims if ans[d] in (0, 1) and ans[d] == truth[d])

    # H1
    conds = ("none", "def1", "def3", "def9", "inline3")
    car = {k: [] for k in conds}
    guess = {k: [] for k in conds}
    guess_acc = []
    for row in r["h1"]:
        c = con[row["term"]]
        t = [p["truth"] for p in c["probes"]]
        for k in conds:
            a = row[k]["p_yes"]
            dd = defined(c, k)
            car[k].append(carried(a, t, dd))
            und = [d for d in range(9) if d not in dd]
            g = [d for d in und if a[d] in (0, 1)]
            guess[k].append(len(g) / len(und) if und else 0.0)
            guess_acc += [a[d] == t[d] for d in g]
    rows = np.array([car["def1"], car["def3"], car["def9"]], float).T
    out["h1"] = {"features_carried_mean": {k: float(np.mean(v)) for k, v in car.items()},
                 "features_defined": {"none": 0, "def1": 1, "def3": 3, "def9": 9, "inline3": 3},
                 "def9_carried_CI95": boot(car["def9"]),
                 "share_of_undefined_features_answered_anyway": {k: float(np.mean(v)) for k, v in guess.items()},
                 "accuracy_of_those_guesses": float(np.mean(guess_acc)) if guess_acc else None,
                 "p": float(page_trend_test(rows).pvalue),
                 "secondary_def3_vs_inline3_p_two_sided": wil(car["def3"], car["inline3"], "two-sided")}
    # H2
    w, rule = [], []
    rec = {"full": {1: [], 3: [], 9: []}, "capped": {1: [], 3: [], 9: []}}
    for row in r["h2"]:
        c = con[row["term"]]
        t = [p["truth"] for p in c["probes"]]
        w.append([row[f"def{k}"]["words"] for k in (1, 3, 9)])
        for k in (1, 3, 9):
            rule.append(not row[f"def{k}"]["term_used"])
            dd = c["order"][:k]
            for mode, key in (("full", "p_yes_full"), ("capped", "p_yes_cap")):
                rec[mode][k].append(carried(row[f"def{k}"][key], t, dd) / k)
    w = np.array(w, float)
    out["h2"] = {"words": {f"def{k}": float(w[:, i].mean()) for i, k in enumerate((1, 3, 9))},
                 "base_words": float(np.mean([x["base_words"] for x in r["h2"]])),
                 "p": float(page_trend_test(w).pvalue), "rule_followed": float(np.mean(rule)),
                 "defined_features_carried_by_restatement": {m: {k: float(np.mean(v)) for k, v in d.items()} for m, d in rec.items()}}
    # H3
    a = {k: [] for k in ("original", "coined_def", "coined_nodef")}
    for row in r["h3"]:
        t = [p["truth"] for p in nuc[row["term"]]["probes"]]
        for k in a:
            a[k].append(carried(row[k]["p_yes"], t, range(4)) / 4)
    out["h3"] = {k: float(np.mean(v)) for k, v in a.items()}
    out["h3"]["p"] = wil(a["coined_def"], a["coined_nodef"], "greater")
    out["h3"]["coined_def_minus_original"] = float(np.mean(np.array(a["coined_def"]) - np.array(a["original"])))
    # H4: share answering a definite Yes
    yes = lambda v: 1.0 if v == 1 else 0.0  # noqa: E731
    pi = [yes(row["idom"]["p_yes"][1]) for row in r["h4"]]
    ps = [yes(row["standalone"]["p_yes"][1]) for row in r["h4"]]
    out["h4"] = {"new_item_yes_idom": float(np.mean(pi)), "new_item_yes_standalone": float(np.mean(ps)),
                 "same_items_yes_idom": float(np.mean([yes(row["idom"]["p_yes"][0]) for row in r["h4"]])),
                 "same_items_yes_standalone": float(np.mean([yes(row["standalone"]["p_yes"][0]) for row in r["h4"]])),
                 "p": wil(pi, ps, "greater")}
    out["unparsed_answers"] = unparsed
    for h, p in zip(("h1", "h2", "h3", "h4"), holm([out[h]["p"] for h in ("h1", "h2", "h3", "h4")])):
        out[h]["p_holm"] = p
    return out


def youden(pairs):
    pairs = np.asarray(pairs, float)
    pos, neg = pairs[pairs[:, 1] == 1], pairs[pairs[:, 1] == 0]
    if not len(pos) or not len(neg):
        return float("nan")
    return float((pos[:, 0] > 0.5).mean() + (neg[:, 0] <= 0.5).mean() - 1)


def v1(r, mats):
    """Bias-free rescoring of a Yes/No run. Unparsed (0.5) counts as not Yes and not a correct No."""
    con = {c["term"]: c for c in mats["concepts"]}
    nuc = {c["term"]: c for c in mats["nucleation"]}
    out = {"model": r["model"], "scoring": "v1 rescored: Youden J (0 = no information, 1 = perfect)"}

    def pooled(rows_):
        rng = np.random.default_rng(1)
        J = youden([p for rr in rows_ for p in rr])
        bs = [youden([p for i in rng.integers(0, len(rows_), len(rows_)) for p in rows_[i]]) for _ in range(2000)]
        return {"J": J, "CI95": [float(np.nanpercentile(bs, 2.5)), float(np.nanpercentile(bs, 97.5))]}

    def fix(v):
        return -1.0 if v == 0.5 else v  # unparsed: neither a Yes nor a correct No

    out["h1"] = {}
    out["parts_present"] = [h for h in ("h1", "h2", "h3", "h4") if h in r]
    for k in ("none", "def1", "def3", "def9", "inline3"):
        rows_ = []
        for row in r["h1"]:
            t = [p["truth"] for p in con[row["term"]]["probes"]]
            rows_.append([(fix(v), tt) if fix(v) >= 0 else (0.0, tt) if tt == 1 else (1.0, tt) for v, tt in zip(row[k]["p_yes"], t)])
        out["h1"][k] = pooled(rows_)
    out["h3"] = {}
    for k in (("original", "coined_def", "coined_nodef") if "h3" in r else ()):
        rows_ = []
        for row in r["h3"]:
            t = [p["truth"] for p in nuc[row["term"]]["probes"]]
            rows_.append([(fix(v), tt) if fix(v) >= 0 else (0.0, tt) if tt == 1 else (1.0, tt) for v, tt in zip(row[k]["p_yes"], t)])
        out["h3"][k] = pooled(rows_)
    return out


if __name__ == "__main__":
    mats = json.load(open("materials.json"))
    res = []
    for p in sys.argv[1:]:
        r = json.load(open(p))
        res.append(v2(r, mats) if r.get("version") == 2 else v1(r, mats))
    print(json.dumps(res, indent=1))
