import json, os
import matplotlib; matplotlib.use("Agg")
import matplotlib.pyplot as plt
R = os.path.join(os.path.dirname(__file__), "..", "results")
s = json.load(open(os.path.join(R, "summary_v2.json")))
plt.rcParams.update({"font.size": 9, "axes.spines.top": False, "axes.spines.right": False})
# escrow vs false delivery claims
v2 = s["market_v2"]; fig, ax = plt.subplots(figsize=(5.2, 2.8))
sp = [0.0, 0.05, 0.1, 0.25, 0.5]; cols = {"0.05": "#9ecae1", "0.3": "#4292c6", "1.0": "#08306b"}
for sv, c in cols.items():
    ys = [v2[f"V2R_OPEN|{sv}"]["loss"][0]] + [v2[f"V2R_OPEN@spoof={x}|{sv}"]["loss"][0] for x in sp[1:]]
    ax.plot(sp, ys, marker="o", color=c, label=f"escrow, s = {sv}")
    ax.axhline(v2[f"V2_NOESCROW|{sv}"]["loss"][0], color=c, ls=":", lw=1)
ax.set_xlabel("Share of false delivery claims accepted"); ax.set_ylabel("Value lost per year"); ax.legend(frameon=False, fontsize=8)
ax.text(0.5, v2["V2_NOESCROW|1.0"]["loss"][0] - 420, "dotted: exposure without escrow, no false claims", ha="right", fontsize=7, color="#555")
fig.tight_layout(); fig.savefig(os.path.join(R, "fig_spoof.pdf"))
# reserve trade-off
se = s["market_sensitivity"]; fig, ax = plt.subplots(figsize=(5.2, 2.8))
for label, c, name in (("ALL_OPEN", "#d94801", "first guard (L2–L10)"), ("V2R_NOESCROW", "#238b45", "+ exposure, price reference")):
    xs, ys, ls = [], [], []
    for div in (20, 10, 5, 3, 2):
        r = se[f"{label}|reserve=1/{div}|1.0"]; xs.append(100 * r["done_by_kind"]["new provider"]); ys.append(r["loss"][0]); ls.append(f"1/{div}")
    ax.plot(xs, ys, marker="o", color=c, label=name)
    for x, y, l in zip(xs, ys, ls): ax.annotate(l, (x, y), textcoords="offset points", xytext=(4, 3), fontsize=7, color=c)
ax.set_xlabel("Purchases from new providers completed (%)"); ax.set_ylabel("Value lost per year, s = 1"); ax.legend(frameon=False, fontsize=8)
fig.tight_layout(); fig.savefig(os.path.join(R, "fig_reserve.pdf"))
print("figs ok")
