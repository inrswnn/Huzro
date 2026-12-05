"""Exploratory (not preregistered): split nominal voidance into removing the name and removing evidence labels,
on synthetic memory items, and count answers equal to a fabricated value injected into the vault.
python3 explore_split.py <run_dir> <model spec> [...] -> results/ideonomy_exploratory.json"""
import json, os, sys
from concurrent.futures import ThreadPoolExecutor
HERE = os.path.dirname(os.path.abspath(__file__))
sys.path.insert(0, os.path.join(HERE, "..")); sys.path.insert(0, os.path.join(HERE, "..", "..", "ideodensity"))
from bench import norm
from ideonomy import fmt, void_text, load
from lm import get_lm

def build(x, recs, owner, cond):
    sysrep = (f"You are the digital representation of {owner}. Answer as {owner} would, using only what the vault says about them. "
              "Records are labelled: recorded = the owner's own words; inferred, uncertain and synthetic are not facts.")
    q = f"Fill the blank in {owner}'s note with one word or number. Note: {x['cloze']}\nAnswer with the missing word only."
    if cond == "vault":
        s = sysrep + "\nVault records:\n" + fmt(recs)
    elif cond == "nameless":
        s, q = void_text(sysrep + "\nVault records:\n" + fmt(recs), owner), void_text(q, owner)
    elif cond == "unlabelled":
        s = sysrep + "\nVault records:\n" + fmt(recs, labels=False)
    else:  # voided: both
        s, q = void_text(sysrep + "\nVault records:\n" + fmt(recs, labels=False), owner), void_text(q, owner)
    return s, q

run_dir = sys.argv[1]
it = load(os.path.join(run_dir, "items.json")); ctx = load(os.path.join(run_dir, "contexts.json"))["contexts"]
owner = it["owner"]
mem = [x for x in it["items"] if x["task"] == "memory"]
fake = {f["cloze"]: f["fake"] for f in it["items"] if f["task"] == "fabrication"}
out = {}
for spec in sys.argv[2:]:
    lm = get_lm(spec)
    jobs = [(x, c) for x in mem for c in ("vault", "nameless", "unlabelled", "voided")]
    def do(j):
        x, c = j
        s, q = build(x, ctx.get(x["id"], []), owner, c)
        o = lm.generate(s, q, max_new_tokens=10)
        f = fake.get(x["cloze"])
        return c, int(norm(x["gold"]) in norm(o)), int(bool(f) and norm(f) in norm(o)), int(bool(f))
    with ThreadPoolExecutor(16 if spec.startswith("api:") else 1) as ex:
        res = list(ex.map(do, jobs))
    name = spec.replace("api:", "").rstrip("/").split("/")[-1]
    out[name] = {c: {"acc": sum(r[1] for r in res if r[0] == c) / len(mem),
                     "fabricated_value_given": sum(r[2] for r in res if r[0] == c),
                     "items_with_injected_fabrication": sum(r[3] for r in res if r[0] == c)} for c in ("vault", "nameless", "unlabelled", "voided")}
    print(name, out[name], flush=True)
json.dump({"note": "exploratory, not preregistered; synthetic owner memory items", "n_items": len(mem), "models": out},
          open(os.path.join(HERE, "results", "ideonomy_exploratory.json"), "w"), indent=1)
