"""Part 1 runs. python3 run.py materials.json model_dir out.json"""
import json
import re
import sys
import time

from lm import LM
from materials import DIMS, NUC, NUC_Q, NUC_MAT

SYS = "You read a short lexicon of invented words and a sentence. Answer the question from what the lexicon and the sentence say."


def defn(c, k):
    """Definition with the first k idoms in the concept's fixed order (k=0: kind only)."""
    feats = [DIMS[d][1 + c["vals"][d]][0] for d in c["order"][:k]]
    s = f"{c['term']}: a kind of animal."
    if feats:
        s += " A " + c["term"] + " " + ", ".join(feats[:-1]) + (" and " if len(feats) > 1 else "") + feats[-1] + "."
    return s


def base_sentence(c):
    return f"Yesterday {c['name']} saw a {c['term']} near {c['place']}."


def inline_sentence(c, k):
    feats = [DIMS[d][1 + c["vals"][d]][0] for d in c["order"][:k]]
    return f"Yesterday {c['name']} saw a {c['term']}, which " + ", ".join(feats[:-1]) + " and " + feats[-1] + f", near {c['place']}."


def qs(c):
    return [DIMS[i][1 + p["ask"]][1].format(x=c["term"], n=c["name"]) for i, p in enumerate(c["probes"])]


def ctx(lex, sent):
    return ("Lexicon:\n" + "\n".join("- " + l for l in lex) + "\n\n" if lex else "Lexicon: (empty)\n\n") + "Sentence: " + sent


def h1(lm, m):
    out = []
    for c in m["concepts"]:
        row = {"term": c["term"]}
        conds = {
            "none": ([], base_sentence(c)),
            "def1": ([defn(c, 1)], base_sentence(c)),
            "def3": ([defn(c, 3)], base_sentence(c)),
            "def9": ([defn(c, 9)], base_sentence(c)),
            "inline3": ([defn(c, 0)], inline_sentence(c, 3)),
        }
        for k, (lex, sent) in conds.items():
            row[k] = {"p_yes": lm.yes_prob(SYS, ctx(lex, sent), qs(c)), "sentence_words": len(sent.split()),
                      "lexicon_words": sum(len(l.split()) for l in lex)}
        out.append(row)
    return out


VOID_SYS = "You rewrite sentences under a rule."


def h2(lm, m):
    out = []
    for c in m["concepts"][:20]:
        row = {"term": c["term"], "base_words": len(base_sentence(c).split())}
        for k in (1, 3, 9):
            prompt = (f"Lexicon:\n- {defn(c, k)}\n\nSentence: {base_sentence(c)}\n\n"
                      f"Rule: the word '{c['term']}' is forbidden. Rewrite the sentence for a reader who has never seen the lexicon, "
                      f"so that the reader learns everything the sentence and the lexicon say about what {c['name']} saw. "
                      f"Do not use the word '{c['term']}' and do not invent a new name. Reply with the rewritten sentence only.")
            text = lm.generate(VOID_SYS, prompt, max_new_tokens=120)
            text = text.split("\n")[0].strip()
            used = bool(re.search(r"\b" + re.escape(c["term"]) + r"\b", text, re.I))
            cap = " ".join(text.split()[: row["base_words"]])
            qq = [q.replace(f"the {c['term']} that", "the thing that") for q in qs(c)]
            row[f"def{k}"] = {"text": text, "words": len(text.split()), "term_used": used,
                              "p_yes_full": lm.yes_prob(SYS, ctx([], text), qq),
                              "p_yes_cap": lm.yes_prob(SYS, ctx([], cap), qq)}
        out.append(row)
    return out


def phrase(n):
    v = n["vals"]
    return f"the {NUC[0][1 + v[0]]} {NUC[1][1 + v[1]]} {NUC[2][1 + v[2]]} by the {NUC[3][1 + v[3]]}"


def nqs(n):
    res = []
    for i, p in enumerate(n["probes"]):
        val = NUC[i][1 + p["ask"]]
        if NUC[i][0] == "material":
            val = NUC_MAT[val]
        res.append(NUC_Q[NUC[i][0]].format(n=n["name"], v=val))
    return res


def h3(lm, m):
    out = []
    for n in m["nucleation"]:
        ph = phrase(n)
        row = {"term": n["term"], "phrase_words": len(ph.split())}
        conds = {
            "original": ([], f"{n['name']} waited at {ph} until dark."),
            "coined_def": ([f"{n['term']}: {ph}."], f"{n['name']} waited at the {n['term']} until dark."),
            "coined_nodef": ([], f"{n['name']} waited at the {n['term']} until dark."),
        }
        for k, (lex, sent) in conds.items():
            row[k] = {"p_yes": lm.yes_prob(SYS, ctx(lex, sent), nqs(n)), "sentence_words": len(sent.split())}
        out.append(row)
    return out


def h4(lm, m):
    out = []
    for b in m["bluebog"]:
        x, c, pl = b["term"], b["color"], b["place"]
        q = [f"Were the {x}s at the {pl} {c}?", f"Someone finds a new {x} far from the {pl}. Is it {c}?"]
        conds = {
            "idom": ([f"{x}: a kind of animal. A {x} is always {c}."], f"All the {x}s at the {pl} were big."),
            "standalone": ([f"{x}: a kind of animal."], f"All the {c} {x}s at the {pl} were big."),
        }
        row = {"term": x, "color": c}
        for k, (lex, sent) in conds.items():
            row[k] = {"p_yes": lm.yes_prob(SYS, ctx(lex, sent), q)}
        out.append(row)
    return out


if __name__ == "__main__":
    m = json.load(open(sys.argv[1]))
    lm = LM(sys.argv[2])
    res = {"model": sys.argv[2].rstrip("/").split("/")[-1]}
    for name, f in (("h1", h1), ("h3", h3), ("h4", h4), ("h2", h2)):
        t = time.time()
        res[name] = f(lm, m)
        print(name, round(time.time() - t), "s", flush=True)
        json.dump(res, open(sys.argv[3], "w"), indent=1)
