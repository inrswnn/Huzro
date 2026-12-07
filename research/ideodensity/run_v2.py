"""Part 1, v2 (6 Dec 2026): same items and conditions as run.py, but each probe may be answered Yes, No or Unknown.

Why: in v1 a reader that answered "No" to every feature the lexicon never mentions was scored correct whenever the
true value happened to be "No" (54% of H1 probes, 46% of H3 probes). Accuracy then rose mechanically and three
different models produced identical answer counts. With Unknown allowed, a feature counts as carried only when the
reader states it correctly.

python3 run_v2.py materials.json <api model> out.json
Values stored in p_yes: 1 = Yes, 0 = No, null = Unknown, "?" = unparsed (scored as not carried, and counted).
"""
import json
import re
import sys
import time
from concurrent.futures import ThreadPoolExecutor

import run
from lm import APILM


class APILM3(APILM):
    def yes_prob(self, system, context, questions):
        qs = "\n".join(f"{i + 1}. {q}" for i, q in enumerate(questions))
        t = self._call(self._msgs(system, context + "\n\nQuestions:\n" + qs +
                                  "\n\nAnswer each question with Yes, No or Unknown, one per line, as: 1. Yes\n"
                                  "Use Unknown when the lexicon and the sentence do not settle the answer."), 1200)
        t = re.sub(r"<think>.*?</think>", "", t, flags=re.S)
        ans = {}
        for line in t.splitlines():
            mm = re.match(r"\s*\**\s*(\d+)\s*[.):\-]\s*\**\s*(yes|no|unknown)\b", line, re.I)
            if mm:
                ans.setdefault(int(mm.group(1)), mm.group(2).lower())
        return [{"yes": 1, "no": 0, "unknown": None}.get(ans.get(i + 1), "?") for i in range(len(questions))]


if __name__ == "__main__":
    m = json.load(open(sys.argv[1]))
    lm = APILM3(sys.argv[2])
    res = {"model": sys.argv[2], "version": 2}
    jobs = {"h1": ("concepts", run.h1, 40), "h3": ("nucleation", run.h3, 40), "h4": ("bluebog", run.h4, 40), "h2": ("concepts", run.h2, 20)}
    with ThreadPoolExecutor(16) as ex:
        for name, (key, f, n) in jobs.items():
            t = time.time()
            parts = ex.map(lambda item: f(lm, {**m, key: [item]}), m[key][:n])
            res[name] = [r for p in parts for r in p]
            print(name, round(time.time() - t), "s", lm.usage, flush=True)
            res["usage"] = lm.usage
            json.dump(res, open(sys.argv[3], "w"), indent=1)
