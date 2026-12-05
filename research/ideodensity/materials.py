"""Builds the Part 1 materials (invented concepts, sentences, probes) from a fixed seed.

python3 materials.py out.json
"""
import json
import os
import random
import sys

SEED = 20261205

# nine binary dimensions: (value A, value B), each a predicate on "the {x} that {n} saw"
DIMS = [
    ("color", ("is always blue", "Is the {x} that {n} saw blue?"), ("is always red", "Is the {x} that {n} saw red?")),
    ("habitat", ("lives in water", "Does the {x} that {n} saw live in water?"), ("lives in the desert", "Does the {x} that {n} saw live in the desert?")),
    ("weight", ("weighs more than 100 kg", "Does the {x} that {n} saw weigh more than 100 kg?"), ("weighs less than 1 kg", "Does the {x} that {n} saw weigh less than 1 kg?")),
    ("time", ("is active only at night", "Is the {x} that {n} saw active only at night?"), ("is active only by day", "Is the {x} that {n} saw active only by day?")),
    ("diet", ("eats only plants", "Does the {x} that {n} saw eat only plants?"), ("eats only meat", "Does the {x} that {n} saw eat only meat?")),
    ("sound", ("makes a loud whistling sound", "Does the {x} that {n} saw make a loud whistling sound?"), ("is completely silent", "Is the {x} that {n} saw completely silent?")),
    ("legs", ("has six legs", "Does the {x} that {n} saw have six legs?"), ("has no legs", "Does the {x} that {n} saw have no legs?")),
    ("smell", ("smells of smoke", "Does the {x} that {n} saw smell of smoke?"), ("smells of flowers", "Does the {x} that {n} saw smell of flowers?")),
    ("life", ("lives more than 100 years", "Does the {x} that {n} saw live more than 100 years?"), ("lives less than one year", "Does the {x} that {n} saw live less than one year?")),
]
NAMES = ["Mira", "Tomas", "Sela", "Bayu", "Ines", "Raka", "Lena", "Joko"]
PLACES = ["the old bridge", "the north gate", "the empty market", "the school yard", "the long road", "the harbor wall"]

# nucleation: a 7-word phrase "the {age} {material} {kind} by the {location}"
NUC = [("age", "old", "new"), ("material", "stone", "wooden"), ("kind", "bridge", "tower"), ("location", "river", "hill")]
NUC_Q = {
    "age": "Was the place where {n} waited {v}?",
    "material": "Was the place where {n} waited made of {v}?",
    "kind": "Was the place where {n} waited a {v}?",
    "location": "Was the place where {n} waited by a {v}?",
}
NUC_MAT = {"stone": "stone", "wooden": "wood"}


def words():
    from english_words import get_english_words_set
    # plus near-words a reader would take as English
    return get_english_words_set(["web2", "gcide"], lower=True) | {"skool", "skul", "frax", "snax"}


def invented(rng, n):
    onset = ["dr", "v", "pl", "m", "qu", "z", "fr", "g", "br", "sk", "t", "n", "kl", "h", "sn", "w"]
    nucleus = ["e", "a", "o", "i", "u", "ai", "oo"]
    coda = ["l", "sk", "n", "rt", "b", "lk", "m", "rp", "x", "nd", "sp", "th"]
    real = words()
    out = set()
    while len(out) < n:
        w = rng.choice(onset) + rng.choice(nucleus) + rng.choice(coda)
        if w not in real and len(w) >= 4:
            out.add(w)
    return sorted(out)


def build():
    rng = random.Random(SEED)
    terms = invented(rng, 120)
    rng.shuffle(terms)
    concepts = []
    for i in range(40):
        x = terms[i]
        vals = [rng.randint(0, 1) for _ in DIMS]
        order = list(range(len(DIMS)))
        rng.shuffle(order)
        # probes: ask about value A or B; exactly balanced yes/no over the whole set by alternating
        probes = []
        for d in range(len(DIMS)):
            ask = rng.randint(0, 1)
            probes.append({"dim": DIMS[d][0], "ask": ask, "truth": int(ask == vals[d])})
        concepts.append({"term": x, "vals": vals, "order": order, "name": rng.choice(NAMES),
                         "place": rng.choice(PLACES), "probes": probes})
    nucs = []
    for i in range(40):
        x = terms[40 + i]
        vals = [rng.randint(0, 1) for _ in NUC]
        probes = []
        for d in range(len(NUC)):
            ask = rng.randint(0, 1)
            probes.append({"dim": NUC[d][0], "ask": ask, "truth": int(ask == vals[d])})
        nucs.append({"term": x, "vals": vals, "name": rng.choice(NAMES), "probes": probes})
    bogs = []
    for i in range(40):
        bogs.append({"term": terms[80 + i], "color": ["blue", "red"][i % 2], "place": rng.choice(["lake", "valley", "forest", "coast"])})
    return {"seed": SEED, "concepts": concepts, "nucleation": nucs, "bluebog": bogs}


if __name__ == "__main__":
    m = build()
    json.dump(m, open(sys.argv[1], "w"), indent=1)
    t = sum(p["truth"] for c in m["concepts"] for p in c["probes"])
    print("concepts", len(m["concepts"]), "yes-probes", t, "of", 40 * 9)
