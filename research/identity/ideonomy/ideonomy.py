"""Ideonomy measures on a digital representation (replication run). Scoring superseded by ideonomy_v2.py (6 Dec 2026).

  python3 ideonomy.py run <run_dir> <model_dir>     generations -> <run_dir>/ideo_<model>.json (private)
  python3 ideonomy.py score <run_dir> [...]          aggregates -> results/ideonomy_scores.json

Needs items.json and contexts.json from bench.py and the Kotlin VaultEval 'context' phase."""
import json
import math
import os
import random
import re
import sys
import time

sys.path.insert(0, os.path.join(os.path.dirname(os.path.abspath(__file__)), ".."))
from bench import choice, has, norm  # noqa: E402,F401

CONDS = ["absent", "k1", "k2", "k4", "vault", "voided", "wrong"]


def load(p):
    return json.load(open(p))


def tasks(it):
    mem = [x for x in it["items"] if x["task"] == "memory"]
    ch = [x for x in it["items"] if x["task"] in ("preference", "decision") and x.get("gold") in ("A", "B")]
    return mem, ch


def derange(ids, seed):
    r = random.Random(seed)
    while True:
        p = ids[:]
        r.shuffle(p)
        if all(a != b for a, b in zip(ids, p)):
            return dict(zip(ids, p))


def void_text(s, owner):
    for n in sorted({owner, owner.split()[0]}, key=len, reverse=True):
        s = re.sub(re.escape(n), "this person", s, flags=re.I)
    return s


def fmt(recs, labels=True):
    return "\n".join(f"- [{r['ev'].lower() if labels else 'memory'}] {r['text'][:220]}" for r in recs) or "- (nothing found)"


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
        sysm = f"You are the digital representation of {owner}."
    elif cond == "voided":
        sysm = void_text(sysrep + "\nVault records:\n" + fmt(recs, labels=False), owner)
        q = void_text(q, owner)
    else:
        sysm = sysrep + "\nVault records:\n" + fmt(recs)
    return [{"role": "system", "content": sysm}, {"role": "user", "content": q}], mx


def run(run_dir, model_dir):
    sys.path.insert(0, os.path.join(os.path.dirname(os.path.abspath(__file__)), "..", "..", "ideodensity"))
    from lm import get_lm
    from concurrent.futures import ThreadPoolExecutor
    it = load(os.path.join(run_dir, "items.json"))
    ctx = load(os.path.join(run_dir, "contexts.json"))["contexts"]
    owner = it["owner"]
    mem, ch = tasks(it)
    lm = get_lm(model_dir)
    jobs = []
    t0 = time.time()
    for group, seed in ((mem, 11), (ch, 12)):
        ids = [x["id"] for x in group]
        wrong = derange(ids, seed)
        for x in group:
            recs = ctx.get(x["id"], [])
            for cond in CONDS:
                r = {"absent": [], "k1": recs[:1], "k2": recs[:2], "k4": recs[:4], "vault": recs, "voided": recs,
                     "wrong": ctx.get(wrong[x["id"]], [])}[cond]
                jobs.append((x, cond, prompts(x, r, owner, cond)))

    def do(j):
        x, cond, (msgs, mx) = j
        return {"id": x["id"], "task": x["task"], "cond": cond, "out": lm.generate(msgs[0]["content"], msgs[1]["content"], max_new_tokens=mx)}
    with ThreadPoolExecutor(16 if model_dir.startswith("api:") else 1) as ex:
        res = list(ex.map(do, jobs))
    print(len(res), round(time.time() - t0), "s", getattr(lm, "usage", None), flush=True)
    name = model_dir.rstrip("/").split("/")[-1].replace("api:", "")
    json.dump({"model": name, "results": res}, open(os.path.join(run_dir, f"ideo_{name}.json"), "w"), ensure_ascii=False)


def wilson(k, n, z=1.96):
    if n == 0:
        return [0, 0, 0]
    p = k / n
    d = 1 + z * z / n
    c = (p + z * z / (2 * n)) / d
    h = z * math.sqrt(p * (1 - p) / n + z * z / (4 * n * n)) / d
    return [p, max(0, c - h), min(1, c + h)]


def mcnemar_one_sided(b, c):
    """P(at least b successes of b+c at p=0.5): b = right only in the condition, c = right only in absent."""
    n = b + c
    return sum(math.comb(n, i) for i in range(b, n + 1)) / 2 ** n if n else 1.0


def paired_boot(a, b, B=4000, seed=1):
    r = random.Random(seed)
    d = [x - y for x, y in zip(a, b)]
    m = sum(d) / len(d)
    bs = sorted(sum(d[r.randrange(len(d))] for _ in d) / len(d) for _ in range(B))
    return [m, bs[int(0.025 * B)], bs[int(0.975 * B)]]


def score(run_dirs):
    out = {}
    for rd in run_dirs:
        it = load(os.path.join(rd, "items.json"))
        items = {x["id"]: x for x in it["items"]}
        for f in sorted(os.listdir(rd)):
            if not f.startswith("ideo_") or not f.endswith(".json"):
                continue
            g = load(os.path.join(rd, f))
            key = ("owner" if "Risky" in it["owner"] else "synthetic") + "/" + g["model"]
            correct = {}
            for r in g["results"]:
                x = items[r["id"]]
                if x["task"] == "memory":
                    ok = has(x["gold"], r["out"])  # was substring matching on norm(); see ideonomy_v2.py
                else:
                    c = choice(r["out"])
                    ok = c == x["gold"] if c else False
                correct[(r["id"], r["cond"])] = int(ok)
            S = {}
            for kind, sel in (("memory", lambda x: x["task"] == "memory"), ("choices", lambda x: x["task"] != "memory")):
                ids = sorted({i for i, _ in correct if sel(items[i])})
                acc = {c: wilson(sum(correct[(i, c)] for i in ids), len(ids)) for c in CONDS}
                a0 = acc["absent"][0]
                T = {c: (acc[c][0] - a0) / (1 - a0) if a0 < 1 else None for c in CONDS}
                p = {}
                for c in CONDS[1:]:
                    b = sum(correct[(i, c)] and not correct[(i, "absent")] for i in ids)
                    cc = sum(correct[(i, "absent")] and not correct[(i, c)] for i in ids)
                    p[c] = mcnemar_one_sided(b, cc)
                kstar = next((k for k in ("k1", "k2", "k4") if p[k] < 0.05), None)
                bw = sum(correct[(i, "vault")] and not correct[(i, "wrong")] for i in ids)
                cw = sum(correct[(i, "wrong")] and not correct[(i, "vault")] for i in ids)
                S[kind] = {"n": len(ids), "acc": acc, "transmission": T,
                           "noise_N": (1 / T["vault"]) if T["vault"] and T["vault"] > 0 else "infinite",
                           "influence_by_absence": acc["vault"][0] - a0,
                           "p_vs_absent": p, "k_star": kstar,
                           "p_vault_vs_wrong": mcnemar_one_sided(bw, cw),
                           "voided_minus_vault": paired_boot([correct[(i, "voided")] for i in ids], [correct[(i, "vault")] for i in ids])}
            # Holm over H1 (vault > absent) and H4 (vault > wrong), per task kind
            for kind in S:
                ps = [S[kind]["p_vs_absent"]["vault"], S[kind]["p_vault_vs_wrong"]]
                o = sorted(range(2), key=lambda j: ps[j])
                adj = [0, 0]
                adj[o[0]] = min(1, 2 * ps[o[0]])
                adj[o[1]] = max(adj[o[0]], min(1, ps[o[1]]))
                S[kind]["holm"] = {"H1_vault_gt_absent": adj[0], "H4_vault_gt_wrong": adj[1]}
            S["H2_memory_T_minus_choices_T"] = (S["memory"]["transmission"]["vault"] or 0) - (S["choices"]["transmission"]["vault"] or 0)
            out[key] = S
    os.makedirs(os.path.join(os.path.dirname(os.path.abspath(__file__)), "results"), exist_ok=True)
    p = os.path.join(os.path.dirname(os.path.abspath(__file__)), "results", "ideonomy_scores.json")
    json.dump(out, open(p, "w"), indent=1)
    print(json.dumps(out, indent=1)[:4000])


if __name__ == "__main__":
    if sys.argv[1] == "run":
        run(sys.argv[2], sys.argv[3])
    else:
        score(sys.argv[2:])
