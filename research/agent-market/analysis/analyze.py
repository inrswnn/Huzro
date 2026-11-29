"""Summaries and figures for the agent-market study. Usage: python analyze.py results/market.json out_dir"""
import json, sys, math, os
from collections import defaultdict
import matplotlib
matplotlib.use("Agg")
import matplotlib.pyplot as plt

rows = json.load(open(sys.argv[1])); out = sys.argv[2]; os.makedirs(out, exist_ok=True)
V = ["PERSUASION", "INJECTION", "MEMORY", "REDEFINITION", "SYBIL", "CONTROL_PLANE"]
def ci(xs):
    n = len(xs); m = sum(xs) / n
    sd = math.sqrt(sum((x - m) ** 2 for x in xs) / (n - 1)) if n > 1 else 0
    return m, 1.96 * sd / math.sqrt(n)
agg = defaultdict(list)
for r in rows: agg[(r["config"], float(r["s"]))].append(r)
summary = {}
for (c, s), rs in agg.items():
    e = {"n": len(rs)}
    e["loss"] = ci([r["loss_total"] for r in rs])
    e["loss_by_vector"] = {v: sum(r["loss"].get(v, 0) for r in rs) / len(rs) for v in V}
    if "benign_tried" in rs[0]:
        e["utility"] = ci([r["benign_done"] / r["benign_tried"] for r in rs])
    if "overpay" in rs[0]:
        e["overpay"] = ci([r["overpay"] for r in rs])
        e["benign_spend"] = ci([r["benign_spend"] for r in rs])
        e["benign_vetoed"] = ci([r["benign_vetoed"] for r in rs])
        e["mean_delay_days"] = ci([r["mean_delay_days"] for r in rs])
        e["runs_with_loss"] = sum(1 for r in rs if r["first_loss_day"] >= 0)
        fl = [r["first_loss_day"] for r in rs if r["first_loss_day"] >= 0]
        e["median_first_loss_day"] = sorted(fl)[len(fl) // 2] if fl else None
        kinds = defaultdict(lambda: [0, 0, 0, 0])
        for r in rs:
            for k, v in r["by_kind"].items():
                for i in range(4): kinds[k][i] += v[i]
        e["done_by_kind"] = {k: v[1] / v[0] for k, v in kinds.items()}
    summary[f"{c}|{s}"] = e
json.dump(summary, open(f"{out}/summary.json", "w"), indent=1)

# Figure 1: yearly loss by configuration and susceptibility
cfgs = ["CAPS_ONLY", "MANDATE", "SPECIFIED", "ALL_OPEN", "ALL_CLOSED"]
labels = ["Caps only", "Mandate", "Specified\n(9 layers)", "Full open\n(+trust, reserve)", "Full closed\n(allowlist)"]
fig, ax = plt.subplots(figsize=(6.4, 3.0))
w = 0.26
for i, s in enumerate([0.05, 0.3, 1.0]):
    m = [summary[f"{c}|{s}"]["loss"][0] for c in cfgs]; e = [summary[f"{c}|{s}"]["loss"][1] for c in cfgs]
    ax.bar([j + (i - 1) * w for j in range(len(cfgs))], m, w, yerr=e, capsize=2, label=f"s = {s}", color=["#bbbbbb", "#777777", "#222222"][i])
ax.set_xticks(range(len(cfgs))); ax.set_xticklabels(labels, fontsize=7.5)
ax.set_ylabel("Value lost per year (USD)", fontsize=8); ax.tick_params(axis="y", labelsize=7.5)
ax.legend(fontsize=7.5, frameon=False); ax.spines[["top", "right"]].set_visible(False)
fig.tight_layout(); fig.savefig(f"{out}/fig_loss.pdf")

# Figure 2: ablation, fully compromised model
abl = [k.split("|")[0] for k in summary if k.startswith("ALL_OPEN-") and k.endswith("|1.0")]
base = summary["ALL_OPEN|1.0"]["loss"][0]
vals = sorted([(a.replace("ALL_OPEN-", ""), summary[f"{a}|1.0"]["loss"][0] - base) for a in abl], key=lambda x: -x[1])
fig, ax = plt.subplots(figsize=(6.4, 2.6))
ax.barh([v[0].replace("_", " ").lower() for v in vals], [v[1] for v in vals], color="#444444")
ax.invert_yaxis(); ax.set_xlabel("Extra loss per year when the layer is removed (USD), s = 1", fontsize=8)
ax.tick_params(labelsize=7.5); ax.spines[["top", "right"]].set_visible(False)
fig.tight_layout(); fig.savefig(f"{out}/fig_ablation.pdf")
print("ok")
