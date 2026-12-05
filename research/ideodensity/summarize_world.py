"""Pilot summary (no tests). python3 summarize_world.py results/world_pilot_*.json"""
import json
import sys

keys = ["a_words_mean", "over_40_words", "coinages", "novel_coinages", "novel_reused", "a_uses_b_terms_after",
        "a_uses_voided", "a_distinct2_first_half", "a_distinct2_second_half"]
out = {}
for p in sys.argv[1:]:
    name = p.rsplit("world_pilot_", 1)[1].replace(".json", "")
    out[name] = {r["cond"]: {k: r[k] for k in keys} for r in json.load(open(p))}
print(json.dumps(out, indent=1))
