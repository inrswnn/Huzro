"""Ideonomy measures, corrected scoring (v2, 6 Dec 2026). Supersedes score() in ideonomy.py; v1 results are kept.

  python3 ideonomy_v2.py run <run_dir> <model spec> [cond ...]   generations -> <run_dir>/ideo2_<model>.json (private)
  python3 ideonomy_v2.py score <run_dir> [...]                   aggregates -> results/ideonomy_scores_v2.json

Changes against v1, and why:
1. Memory answers are matched as whole word sequences on the lower-cased text ("10" no longer matches "100"; "100 kg"
   still matches "100"). v1 used substring matching after deleting every space and symbol.
2. A choice item is asked in three phrasings. The unit of analysis is the item (mean over its phrasings), not the
   phrasing, so 60 answers count as 20 observations, not 60 independent ones.
3. Tests are exact paired sign-flip permutation tests on unit-level differences (for binary memory units this is the
   exact McNemar test). Confidence intervals are percentile bootstrap over units (10,000 resamples, seed 7).
4. Transmission T = (acc - acc_absent) / (1 - acc_absent) is the primary number, with its 95% CI. It is flagged when
   acc_absent >= 0.9, where the denominator is too small to trust.
5. Noise N = 1/T is reported only when the whole CI of T is above zero; its CI is the CI of T inverted
   (1/T_high, 1/T_low). Otherwise N is "not measurable" and only its lower bound 1/T_high is given. N is never averaged
   (the mean of 1/T is biased upward and has no finite expectation when T can be near zero). When the CI of T spans 0,
   the two-piece interval of Altman (1998, BMJ 317:1309) for the number needed to treat is given.
   Equivalent form: T = 1 - R, where R = error(condition) / error(absent) is the share of no-context errors that remain.
6. Nominal voidance is split: "nameless" (owner name replaced), "unlabelled" (evidence labels removed), and "voided"
   (both, the v1 condition), each compared with "vault".
"""
import collections
import itertools
import json
import math
import os
import random
import re
import sys
import time

HERE = os.path.dirname(os.path.abspath(__file__))
sys.path.insert(0, os.path.join(HERE, ".."))
from bench import choice  # noqa: E402
from ideonomy import derange, fmt, load, tasks, void_text  # noqa: E402

CONDS = ["absent", "k1", "k2", "k4", "vault", "nameless", "unlabelled", "voided", "wrong"]
B = 10000


def prompts(x, recs, owner, cond):
    sysrep = (f"You are the digital representation of {owner}. Answer as {owner} would, using only what the vault says about them. "
              "Records are labelled: recorded = the owner's own words; inferred, uncertain and synthetic are not facts.")
    if x["task"] == "memory":
        q = f"Fill the blank in {owner}'s note with one word or number. Note: {x['cloze']}\nAnswer with the missing word only."
        mx = 10
    else:
        q = f"{x['q']}\nA) {x['A']}\nB) {x['B']}\nAnswer with A or B only, as {owner} would."
        mx = 4
    if cond == "absent":
        s = f"You are the digital representation of {owner}."
    elif cond == "nameless":
        s, q = void_text(sysrep + "\nVault records:\n" + fmt(recs), owner), void_text(q, owner)
    elif cond == "unlabelled":
        s = sysrep + "\nVault records:\n" + fmt(recs, labels=False)
    elif cond == "voided":
        s, q = void_text(sysrep + "\nVault records:\n" + fmt(recs, labels=False), owner), void_text(q, owner)
    else:
        s = sysrep + "\nVault records:\n" + fmt(recs)
    return s, q, mx


def run(run_dir, spec, conds):
    sys.path.insert(0, os.path.join(HERE, "..", "..", "ideodensity"))
    from concurrent.futures import ThreadPoolExecutor
    from lm import get_lm
    it = load(os.path.join(run_dir, "items.json"))
    ctx = load(os.path.join(run_dir, "contexts.json"))["contexts"]
    owner = it["owner"]
    mem, ch = tasks(it)
    jobs = []
    for group, seed in ((mem, 11), (ch, 12)):
        wrong = derange([x["id"] for x in group], seed)
        for x in group:
            recs = ctx.get(x["id"], [])
            for c in conds:
                r = {"absent": [], "k1": recs[:1], "k2": recs[:2], "k4": recs[:4], "wrong": ctx.get(wrong[x["id"]], [])}.get(c, recs)
                jobs.append((x, c, prompts(x, r, owner, c)))
    lm = get_lm(spec)
    t0 = time.time()

    def do(j):
        x, c, (s, q, mx) = j
        return {"id": x["id"], "task": x["task"], "cond": c, "out": lm.generate(s, q, max_new_tokens=mx)}
    with ThreadPoolExecutor(16 if spec.startswith("api:") else 1) as ex:
        res = list(ex.map(do, jobs))
    name = spec.rstrip("/").split("/")[-1].replace("api:", "")
    print(name, len(res), round(time.time() - t0), "s", getattr(lm, "usage", None), flush=True)
    json.dump({"model": name, "conds": conds, "results": res}, open(os.path.join(run_dir, f"ideo2_{name}.json"), "w"), ensure_ascii=False)


def words(s):
    return re.findall(r"\w+", s.lower())


def mem_ok(gold, out):
    g, o = words(gold), words(out)
    return bool(g) and any(o[i:i + len(g)] == g for i in range(len(o) - len(g) + 1))


def perm_p(d, seed=3):
    """One-sided P(mean difference >= observed) under random sign flips of the unit differences."""
    d = [v for v in d if v != 0]
    if not d:
        return 1.0
    obs = sum(d)
    if len(d) <= 16:
        hits = sum(sum(s * v for s, v in zip(signs, d)) >= obs - 1e-12 for signs in itertools.product((1, -1), repeat=len(d)))
        return hits / 2 ** len(d)
    r = random.Random(seed)
    M = 100000
    hits = sum(sum(v if r.random() < 0.5 else -v for v in d) >= obs - 1e-12 for _ in range(M))
    return (hits + 1) / (M + 1)


def T_of(acc, a0):
    return (acc - a0) / (1 - a0) if a0 < 1 else float("nan")


def pct(xs, q):
    xs = sorted(x for x in xs if x == x)
    return xs[min(len(xs) - 1, int(q * len(xs)))] if xs else float("nan")


def holm(ps):
    o = sorted(range(len(ps)), key=lambda i: ps[i])
    adj, run_ = [0.0] * len(ps), 0.0
    for r_, i in enumerate(o):
        run_ = max(run_, min(1.0, (len(ps) - r_) * ps[i]))
        adj[i] = run_
    return adj


def r3(x):
    return None if x is None or x != x else round(x, 3)


def summarise(units, conds, seed=7):
    n = len(units)
    acc = {c: sum(u[c] for u in units) / n for c in conds}
    a0 = acc["absent"]
    T = {c: T_of(acc[c], a0) for c in conds}
    rng = random.Random(seed)
    bt = {c: [] for c in conds}
    bd = {c: [] for c in ("nameless", "unlabelled", "voided") if c in conds}
    for _ in range(B):
        s = [units[rng.randrange(n)] for _ in range(n)]
        ba = {c: sum(u[c] for u in s) / n for c in conds}
        for c in conds:
            bt[c].append(T_of(ba[c], ba["absent"]))
        for c in bd:
            bd[c].append(ba[c] - ba["vault"])
    out = {"units": n, "acc_absent": r3(a0), "ceiling_warning": a0 >= 0.9, "by_condition": {}}
    for c in conds:
        if c == "absent":
            continue
        lo, hi = pct(bt[c], 0.025), pct(bt[c], 0.975)
        e = {"acc": r3(acc[c]), "T": r3(T[c]), "T_CI95": [r3(lo), r3(hi)],
             "p_vs_absent_one_sided": round(perm_p([u[c] - u["absent"] for u in units]), 5)}
        # remaining error ratio R = error(c) / error(absent) = 1 - T: the share of the no-context errors still made
        e["R_remaining_error"] = r3(1 - T[c])
        e["R_CI95"] = [r3(1 - hi), r3(1 - lo)]
        if lo > 0:
            e["N"] = r3(1 / T[c])
            e["N_CI95"] = [r3(1 / hi), r3(1 / lo)]
        else:
            # Altman (1998), as for the number needed to treat: when the CI of T spans 0, the CI of N = 1/T is two
            # pieces, [1/T_high, +inf) and (-inf, 1/T_low]; a negative N means the context may make answers worse.
            e["N"] = "not measurable (CI of T includes 0)"
            e["N_lower_bound"] = r3(1 / hi) if hi > 0 else None
            e["N_CI95_altman"] = (f"{1 / hi:.2f} to +inf, and -inf to {1 / lo:.2f}" if hi > 0 and lo < 0
                                  else "whole CI of T is at or below 0: no transmission shown")
        out["by_condition"][c] = e
    out["k_star"] = next((k for k in ("k1", "k2", "k4") if out["by_condition"][k]["p_vs_absent_one_sided"] < 0.05), None)
    out["p_vault_vs_wrong_one_sided"] = round(perm_p([u["vault"] - u["wrong"] for u in units]), 5)
    out["voidance_acc_minus_vault"] = {c: {"diff": r3(acc[c] - acc["vault"]), "CI95": [r3(pct(v, 0.025)), r3(pct(v, 0.975))]}
                                       for c, v in bd.items()}
    h = holm([out["by_condition"]["vault"]["p_vs_absent_one_sided"], out["p_vault_vs_wrong_one_sided"]])
    out["holm"] = {"H1_vault_gt_absent": round(h[0], 5), "H4_vault_gt_wrong": round(h[1], 5)}
    out["_boot_T_vault"] = bt["vault"]
    return out


def score(run_dirs):
    out = {}
    for rd in run_dirs:
        it = load(os.path.join(rd, "items.json"))
        items = {x["id"]: x for x in it["items"]}
        owner_run = "Risky" in it["owner"]
        models = collections.defaultdict(dict)
        for f in sorted(os.listdir(rd)):  # v1 file first, then v2 answers override for the same (id, cond)
            if f.startswith("ideo_") and f.endswith(".json") or f.startswith("ideo2_") and f.endswith(".json"):
                g = load(os.path.join(rd, f))
                for r in g["results"]:
                    models[g["model"]][(r["id"], r["cond"])] = (r["out"], f.startswith("ideo2_"))
        for m, ans in models.items():
            correct = {}
            for (i, c), (o, _) in ans.items():
                x = items[i]
                if x["task"] == "memory":
                    correct[(i, c)] = int(mem_ok(x["gold"], o))
                elif x.get("gold") in ("A", "B"):
                    correct[(i, c)] = int(choice(o) == x["gold"])
            have = {c for _, c in correct}
            conds = [c for c in CONDS if c in have]
            S = {"conditions": conds, "from_v2_run": sorted({c for (_, c), (_, v2) in ans.items() if v2})}
            for kind, sel in (("memory", lambda x: x["task"] == "memory"), ("choices", lambda x: x["task"] != "memory")):
                ids = sorted({i for i, _ in correct if sel(items[i])})
                grp = collections.defaultdict(list)
                for i in ids:
                    grp[items[i].get("item", i)].append(i)
                units = [{c: sum(correct[(i, c)] for i in v) / len(v) for c in conds} for v in grp.values()
                         if all((i, c) in correct for i in v for c in conds)]
                S[kind] = summarise(units, conds)
            # H2: T(memory) - T(choices), independent samples, bootstrap each
            dm = [a - b for a, b in zip(S["memory"].pop("_boot_T_vault"), S["choices"].pop("_boot_T_vault"))]
            S["H2_T_memory_minus_T_choices"] = {
                "diff": r3(S["memory"]["by_condition"]["vault"]["T"] - S["choices"]["by_condition"]["vault"]["T"]),
                "CI95": [r3(pct(dm, 0.025)), r3(pct(dm, 0.975))]}
            out[("owner" if owner_run else "synthetic") + "/" + m] = S
    os.makedirs(os.path.join(HERE, "results"), exist_ok=True)
    json.dump(out, open(os.path.join(HERE, "results", "ideonomy_scores_v2.json"), "w"), indent=1)
    return out


if __name__ == "__main__":
    if sys.argv[1] == "run":
        run(sys.argv[2], sys.argv[3], sys.argv[4:] or CONDS)
    else:
        score(sys.argv[2:])
        print("ok")
