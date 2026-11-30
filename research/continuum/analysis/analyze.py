import json, math, os, random
from collections import defaultdict
R = os.path.join(os.path.dirname(__file__), "..", "results")
rows = json.load(open(os.path.join(R, "existence.json")))
def ci(xs):
    n = len(xs); m = sum(xs) / n; sd = math.sqrt(sum((x - m) ** 2 for x in xs) / (n - 1)) if n > 1 else 0
    return [m, 1.96 * sd / math.sqrt(n)]
g = defaultdict(list)
for r in rows: g[(r["verify"], r["policy"])].append(r)
S = {}
for (v, p), rs in g.items():
    S[f"{v}|{p}"] = {
        "n": len(rs),
        "fraud_share": ci([r["paid_bad"] / max(1, r["paid"]) for r in rs]),
        "good_unpaid_share": ci([r["good_unpaid"] / max(1, r["good_total"]) for r in rs]),
        "cheater_income": ci([r["cheater_income"] for r in rs]),
        "ring_cost": rs[0]["ring_cost"],
        "deleted": {k: ci([r["deleted"][k] for r in rs]) for k in ("human", "emergent", "cheater", "sybil")},
        "preserved_end": {k: ci([r["end"][k]["PRESERVED"] for r in rs]) for k in ("human", "emergent")},
        "active_share": {k: ci([r["active_share"][k] for r in rs]) for k in ("human", "emergent", "cheater")},
        "unfunded_days": ci([r["unfunded_days"] for r in rs]),
        "unfunded_any": sum(r["unfunded_days"] > 0 for r in rs) / len(rs),
        "gini": ci([r["gini"] for r in rs]),
        "pool_end": ci([r["pool"] for r in rs]),
        "paid": ci([r["paid"] for r in rs]),
        "disputes": ci([r["disputes"] for r in rs]),
        "consistent": all(r["consistent"] for r in rs),
    }
json.dump(S, open(os.path.join(R, "summary.json"), "w"), indent=1)
for k in sorted(S):
    s = S[k]
    print(k, "fraud %.3f" % s["fraud_share"][0], "goodUnpaid %.3f" % s["good_unpaid_share"][0], "cheat %d/%d" % (s["cheater_income"][0], s["ring_cost"]),
          "del h%.1f e%.1f" % (s["deleted"]["human"][0], s["deleted"]["emergent"][0]), "pres h%.1f e%.1f" % (s["preserved_end"]["human"][0], s["preserved_end"]["emergent"][0]),
          "act h%.2f e%.2f" % (s["active_share"]["human"][0], s["active_share"]["emergent"][0]), "unf %d (%.2f)" % (s["unfunded_days"][0], s["unfunded_any"]),
          "gini %.2f" % s["gini"][0], "pool %d" % s["pool_end"][0], "ok" if s["consistent"] else "INCONSISTENT")
