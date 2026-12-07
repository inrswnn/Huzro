"""Part 1, v2 for local models: Yes / No / Unknown, scored from next-token probabilities.

python3 run_v2_local.py materials.json <model dir> out.json

Each probe is answered by the most probable of the three answer classes (summed over the token variants "Yes",
" Yes", "yes" and likewise). Stored like run_v2.py: 1 = Yes, 0 = No, null = Unknown. The class probabilities are
stored too, so other decision rules can be checked later.
"""
import copy
import json
import os
import sys
import time

import torch

import run
from lm import LM


class LM3(LM):
    def __init__(self, path):
        super().__init__(path)
        self.unk = [self.tok.encode(w, add_special_tokens=False)[0] for w in ("Unknown", " Unknown", "unknown")]
        self.probs = []

    @torch.no_grad()
    def yes_prob(self, system, context, questions):
        marker = "\u0000Q\u0000"
        full = self._chat(system, context + "\n\nQuestion: " + marker +
                          "\nAnswer with Yes, No or Unknown only. Use Unknown when the lexicon and the sentence do not settle it.")
        pre, post = full.split(marker)
        pre_ids = self.tok(pre, return_tensors="pt", add_special_tokens=False).input_ids
        out = self.model(pre_ids, use_cache=True)
        cache = out.past_key_values
        res = []
        for q in questions:
            ids = self.tok(q + post, return_tensors="pt", add_special_tokens=False).input_ids
            o = self.model(ids, past_key_values=copy.deepcopy(cache), use_cache=True)
            lp = torch.log_softmax(o.logits[0, -1], -1)
            s = torch.stack([torch.logsumexp(lp[self.yes], 0), torch.logsumexp(lp[self.no], 0), torch.logsumexp(lp[self.unk], 0)])
            p = torch.softmax(s, 0).tolist()
            self.probs.append([round(x, 4) for x in p])
            res.append([1, 0, None][max(range(3), key=lambda i: p[i])])
        return res


if __name__ == "__main__":
    m = json.load(open(sys.argv[1]))
    lm = LM3(sys.argv[2])
    res = {"model": sys.argv[2].rstrip("/").split("/")[-1], "version": 2, "scoring": "argmax over Yes/No/Unknown"}
    if os.path.exists(sys.argv[3]):  # resume an interrupted run: finished hypotheses are kept as they are
        res = json.load(open(sys.argv[3]))
    for name, f in (("h1", run.h1), ("h3", run.h3), ("h4", run.h4), ("h2", run.h2)):
        if name in res:
            continue
        t, k0 = time.time(), len(lm.probs)
        res[name] = f(lm, m)
        res.setdefault("class_probs_by_h", {})[name] = lm.probs[k0:]
        print(name, round(time.time() - t), "s", flush=True)
        json.dump(res, open(sys.argv[3], "w"))
