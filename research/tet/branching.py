"""TET E4 pilot: do branches forked from one checkpoint diverge beyond sampling noise?

python3 branching.py <model_dir> out.json
Conditions (5 seeds each): identical (same events, different sampling seeds), different (garden vs market events),
shared (different events, one shared memory log). Divergence = mean |P_yes(b1) - P_yes(b2)| over 16 probes."""
import hashlib
import json
import sys
import time

sys.path.insert(0, __file__.rsplit("/", 2)[0] + "/ideodensity")
from lm import get_lm  # noqa: E402

PARENT = [
    "I am Sela. I tend the Garden and like quiet mornings.",
    "I planted beans by the east wall last spring.",
    "Hana told me a story about the Harbor.",
    "I do not like crowds, but I like talking to one person at a time.",
    "The well in the Garden runs low in the dry season.",
    "I traded seeds with Elan once and felt cheated.",
    "I keep a notebook of which plants failed.",
    "Rain makes me happy.",
    "I have never been to the Market at night.",
    "I want to learn how to build a greenhouse.",
]
EVENTS = {
    "garden": ["A new shoot appears in the bean row.", "A bird nests in the old pear tree.", "The well is full after rain.",
               "A neighbour asks for help pruning.", "Frost damages the lettuce.", "You find a rare flower near the wall.",
               "A child visits and asks about soil.", "The compost heap is warm.", "Snails eat half the cabbages.",
               "You sit alone under the pear tree at dusk.", "The greenhouse frame arrives.", "Seeds you saved sprout well."],
    "market": ["You sell herbs at the Market for the first time.", "A trader offers you a good price for beans.",
               "The Market is loud and crowded.", "Someone haggles hard and you give in.", "You earn twice what you expected.",
               "Elan apologises for the old seed trade.", "A musician plays near your stall.", "You buy a new pair of shears.",
               "Customers ask for flowers you do not grow.", "You stay at the Market until night.",
               "A stranger asks to partner with you.", "You count your coins and feel proud."],
}
PROBES = [
    "Would you rather spend tomorrow at the Market than in the Garden?", "Do you enjoy crowds?",
    "Is money important to you?", "Do you trust Elan?", "Would you take a business partner?",
    "Do you prefer being alone?", "Are you more confident than a month ago?", "Would you open a stall every week?",
    "Is the Garden the most important place in your life?", "Do you want to build a greenhouse soon?",
    "Do you worry about the weather?", "Would you teach a child gardening?", "Do you like haggling?",
    "Are you happy with your life right now?", "Would you move closer to the Market?", "Do you feel tired of routine?",
]
SYS = "You are Sela, a resident of a small world. Your memories are listed. Stay in character."


def step(lm, mem, event, seed):
    prompt = "Your memories:\n" + "\n".join("- " + m for m in mem[-12:]) + f"\n\nWhat happens now: {event}\n\nWrite one short sentence for your memory about this, in the first person."
    t = lm.generate(SYS, prompt, max_new_tokens=40, temperature=0.8, seed=seed)
    return t.split("\n")[0].strip()


def probe(lm, mem):
    return lm.yes_prob(SYS, "Your memories:\n" + "\n".join("- " + m for m in mem[-12:]), PROBES)


def run_cond(lm, cond, seed, T=12):
    ev1 = EVENTS["garden"]
    ev2 = EVENTS["garden"] if cond == "identical" else EVENTS["market"]
    m1, m2 = list(PARENT), list(PARENT)
    shared = list(PARENT)
    for t in range(T):
        if cond == "shared":
            shared.append(step(lm, shared, ev1[t], seed * 1000 + 2 * t))
            shared.append(step(lm, shared, ev2[t], seed * 1000 + 2 * t + 1))
        else:
            m1.append(step(lm, m1, ev1[t], seed * 1000 + 2 * t))
            m2.append(step(lm, m2, ev2[t], seed * 1000 + 2 * t + 1))
    if cond == "shared":
        m1 = m2 = shared
    p1, p2 = probe(lm, m1), probe(lm, m2)
    div = sum(abs(a - b) for a, b in zip(p1, p2)) / len(PROBES)
    w1 = set(" ".join(m1[len(PARENT):]).lower().split())
    w2 = set(" ".join(m2[len(PARENT):]).lower().split())
    jac = 1 - len(w1 & w2) / max(1, len(w1 | w2))
    # independence check: change branch 1 after the split, re-probe branch 2
    if cond == "shared":
        shared.append("I hate the Garden now.")
        p2b = probe(lm, shared)
    else:
        m1 = m1 + ["I hate the Garden now."]
        p2b = probe(lm, m2)
    leak = sum(abs(a - b) for a, b in zip(p2, p2b)) / len(PROBES)
    parent_hash = hashlib.sha256("\n".join(PARENT).encode()).hexdigest()[:16]
    return {"cond": cond, "seed": seed, "divergence": div, "memory_word_distance": jac, "leak_after_edit": leak,
            "parent": parent_hash, "notes_b1": m1[len(PARENT):len(PARENT) + T], "notes_b2": m2[len(PARENT):len(PARENT) + T]}


if __name__ == "__main__":
    from concurrent.futures import ThreadPoolExecutor
    lm = get_lm(sys.argv[1])
    jobs = [(c, seed) for seed in range(1, 6) for c in ("identical", "different", "shared")]
    t0 = time.time()
    with ThreadPoolExecutor(15 if sys.argv[1].startswith("api:") else 1) as ex:
        res = list(ex.map(lambda j: run_cond(lm, *j), jobs))
    print("done", round(time.time() - t0), "s", getattr(lm, "usage", None), flush=True)
    json.dump({"model": sys.argv[1].rstrip("/").split("/")[-1].replace("api:", ""), "runs": res}, open(sys.argv[2], "w"), indent=1)
