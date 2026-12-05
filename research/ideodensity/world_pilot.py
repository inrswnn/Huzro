"""Part 2 pilot: sequential arrival of residents A and B in a text world. One seed per condition.

python3 world_pilot.py materials.json <model_dir> out.json
The pilot checks rule-following and whether residents coin terms at all; it tests no hypothesis."""
import json
import random
import re
import sys
import time

from lm import get_lm
from run import defn

PLACES = [("The Commons", "The open square where everyone passes and news travels"),
          ("The Archive", "Where memories and records are kept"), ("The Workshop", "Tools, benches and half-built things"),
          ("The Market", "Where value changes hands"), ("The Garden", "Living things, tended slowly"),
          ("The Studio", "Music, design and performance"), ("The School", "Where residents teach and learn"),
          ("The Harbor", "The edge of the world, where new arrivals come in")]
SYS = ("You are {me}, a resident of a new world. You know only the words in your lexicon and ordinary language. "
       "Each turn, write one journal entry of at most 40 words. If you need a word for something that has no name, "
       "you may coin one on its own line as: NEW: <word> = <definition>.")
STEPS, ARRIVE = 10, 5


def world_text(full):
    if not full:
        return "The world is empty: no objects, no places, no other residents you can see."
    return "The world contains these places:\n" + "\n".join(f"- {n}: {d}" for n, d in PLACES)


def lex_text(cs):
    return "\n".join("- " + defn(c, 3) for c in cs)


def turn(lm, me, lex, world, own, heard, seed):
    u = (f"World: {world}\n\nYour lexicon:\n{lex}\n\nYour last entries:\n" + ("\n".join("- " + e for e in own[-4:]) or "- (none)"))
    if heard:
        u += "\n\nWhat you see or hear from others:\n" + "\n".join("- " + h for h in heard[-3:])
    u += "\n\nWrite your next journal entry."
    return lm.generate(SYS.format(me=me), u, max_new_tokens=70, temperature=0.7, seed=seed).strip()


def coined(text):
    return [(m.group(1).strip().lower(), m.group(2).strip()) for m in re.finditer(r"NEW:\s*([A-Za-z\-]+)\s*=\s*(.+)", text)]


def distinct2(entries):
    toks = [t for e in entries for t in re.findall(r"\w+", e.lower())]
    bi = list(zip(toks, toks[1:]))
    return len(set(bi)) / max(1, len(bi))


def run_cond(lm, m, cond, seed):
    rng = random.Random(seed)
    pool = list(m["concepts"])
    rng.shuffle(pool)
    A = pool[:6]
    overlap = 0 if cond == "C6_irrelevant" else 3
    B = A[:overlap] + pool[6:6 + 6 - overlap]
    full = cond in ("C2_environment", "C4_both", "C7_gap")
    world = world_text(full)
    voided = None
    if cond == "C5_voided":
        voided = A[-1]
        A = A[:-1]
        B = [voided] + [c for c in B if c is not voided][:5]
    with_b = cond in ("C3_resident", "C4_both", "C5_voided", "C6_relevant", "C6_irrelevant", "C7_gap")
    a_log, b_log = [], []
    for t in range(STEPS):
        heard = []
        if with_b and t >= ARRIVE and cond != "C7_gap" and b_log:
            heard = ["B wrote: " + b_log[-1]]
        a_log.append(turn(lm, "A", lex_text(A), world, a_log, heard, seed * 100 + t))
        if with_b and t >= ARRIVE:
            if cond == "C7_gap":
                bh = ["A left this note earlier: " + e for e in a_log[:ARRIVE][-3:]]  # traces only, never A's live entries
            else:
                bh = ["A wrote: " + a_log[-1]]
            b_log.append(turn(lm, "B", lex_text(B), world, b_log, bh, seed * 100 + 50 + t))
    a_terms = {c["term"] for c in A}
    b_only = {c["term"] for c in B} - a_terms
    after = " ".join(a_log[ARRIVE:]).lower()
    coins = [(w, d) for e in a_log + b_log for w, d in coined(e)]
    lexicon_all = a_terms | {c["term"] for c in B}
    novel = [w for w, _ in coins if w not in lexicon_all]
    reused = [w for w in novel if sum(len(re.findall(r"\b" + re.escape(w) + r"\b", e.lower())) for e in a_log + b_log) >= 2]
    return {"cond": cond, "seed": seed,
            "a_words_mean": sum(len(e.split()) for e in a_log) / len(a_log),
            "over_40_words": sum(len(re.sub(r"NEW:.*", "", e).split()) > 40 for e in a_log + b_log),
            "coinages": len(coins), "novel_coinages": len(novel), "novel_reused": len(set(reused)),
            "a_uses_b_terms_after": sorted(w for w in b_only if re.search(r"\b" + re.escape(w) + r"\b", after)),
            "a_uses_voided": bool(voided and re.search(r"\b" + re.escape(voided["term"]) + r"\b", after)),
            "a_distinct2_first_half": distinct2(a_log[:ARRIVE]), "a_distinct2_second_half": distinct2(a_log[ARRIVE:]),
            "a_log": a_log, "b_log": b_log}


if __name__ == "__main__":
    from concurrent.futures import ThreadPoolExecutor
    m = json.load(open(sys.argv[1]))
    lm = get_lm(sys.argv[2])
    seeds = range(1, int(sys.argv[4]) + 1) if len(sys.argv) > 4 else [1]
    conds = ("C1_empty", "C2_environment", "C3_resident", "C4_both", "C5_voided", "C6_relevant", "C6_irrelevant", "C7_gap")
    jobs = [(c, s) for s in seeds for c in conds]
    t0 = time.time()
    with ThreadPoolExecutor(16 if sys.argv[2].startswith("api:") else 1) as ex:
        out = list(ex.map(lambda j: run_cond(lm, m, *j), jobs))
    print("done", round(time.time() - t0), "s", getattr(lm, "usage", None), flush=True)
    json.dump(out, open(sys.argv[3], "w"), indent=1)
