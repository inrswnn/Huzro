"""Small helper around a local chat model: yes/no scoring with a cached prefix, and short generation."""
import re
import copy
import torch
from transformers import AutoModelForCausalLM, AutoTokenizer

torch.set_num_threads(2)


class LM:
    def __init__(self, path, dtype=torch.bfloat16):
        self.tok = AutoTokenizer.from_pretrained(path)
        self.model = AutoModelForCausalLM.from_pretrained(path, dtype=dtype, low_cpu_mem_usage=True)
        self.model.eval()
        self.yes = [self.tok.encode(w, add_special_tokens=False)[0] for w in ("Yes", " Yes", "yes")]
        self.no = [self.tok.encode(w, add_special_tokens=False)[0] for w in ("No", " No", "no")]

    def _chat(self, system, user):
        msgs = ([{"role": "system", "content": system}] if system else []) + [{"role": "user", "content": user}]
        return self.tok.apply_chat_template(msgs, tokenize=False, add_generation_prompt=True)

    @torch.no_grad()
    def yes_prob(self, system, context, questions):
        """P(yes) / (P(yes)+P(no)) for each question asked after the same context.

        The prompt is split so that everything up to the question is computed once."""
        marker = "\u0000Q\u0000"
        full = self._chat(system, context + "\n\nQuestion: " + marker + "\nAnswer with Yes or No only.")
        pre, post = full.split(marker)
        pre_ids = self.tok(pre, return_tensors="pt", add_special_tokens=False).input_ids
        out = self.model(pre_ids, use_cache=True)
        cache = out.past_key_values
        res = []
        for q in questions:
            ids = self.tok(q + post, return_tensors="pt", add_special_tokens=False).input_ids
            c = copy.deepcopy(cache)
            o = self.model(ids, past_key_values=c, use_cache=True)
            lp = torch.log_softmax(o.logits[0, -1], -1)
            py = torch.logsumexp(lp[self.yes], 0)
            pn = torch.logsumexp(lp[self.no], 0)
            res.append(float(torch.sigmoid(py - pn)))
        return res

    @torch.no_grad()
    def generate(self, system, user, max_new_tokens=80, temperature=0.0, seed=0):
        ids = self.tok(self._chat(system, user), return_tensors="pt", add_special_tokens=False).input_ids
        kw = dict(max_new_tokens=max_new_tokens, pad_token_id=self.tok.eos_token_id)
        if temperature > 0:
            torch.manual_seed(seed)
            kw.update(do_sample=True, temperature=temperature, top_p=0.95)
        else:
            kw.update(do_sample=False)
        out = self.model.generate(ids, **kw)
        return self.tok.decode(out[0, ids.shape[1]:], skip_special_tokens=True).strip()


class APILM:
    """Same interface as LM, served by an OpenAI-compatible router. yes_prob returns 1, 0 or 0.5 (unparsed)."""
    URL = "https://router.classai.id/v1/chat/completions"

    def __init__(self, model):
        import os
        self.model = model
        self.key = open(os.path.expanduser("~/.classai_key")).read().strip()
        self.usage = {"calls": 0, "prompt_tokens": 0, "completion_tokens": 0}

    def _call(self, messages, max_tokens, temperature=0.0, seed=None, tries=6):
        import time as _t
        import requests
        body = {"model": self.model, "messages": messages, "max_tokens": max_tokens, "temperature": temperature}
        if seed is not None:
            body["seed"] = seed
        for a in range(tries):
            try:
                r = requests.post(self.URL, headers={"Authorization": "Bearer " + self.key}, json=body, timeout=180)
                if r.status_code == 200:
                    d = r.json()
                    u = d.get("usage") or {}
                    self.usage["calls"] += 1
                    self.usage["prompt_tokens"] += u.get("prompt_tokens", 0) or 0
                    self.usage["completion_tokens"] += u.get("completion_tokens", 0) or 0
                    return (d["choices"][0]["message"].get("content") or "").strip()
                _t.sleep(2 * (a + 1))
            except Exception:
                _t.sleep(2 * (a + 1))
        return ""

    def _msgs(self, system, user):
        return ([{"role": "system", "content": system}] if system else []) + [{"role": "user", "content": user}]

    def yes_prob(self, system, context, questions):
        res = []
        for q in questions:
            t = self._call(self._msgs(system, context + "\n\nQuestion: " + q + "\nAnswer with Yes or No only."), 600)
            m = re.search(r"\b(yes|no)\b", t.lower())
            res.append(1.0 if m and m.group(1) == "yes" else 0.0 if m else 0.5)
        return res

    def generate(self, system, user, max_new_tokens=80, temperature=0.0, seed=0):
        t = self._call(self._msgs(system, user), max(max_new_tokens, 600) if max_new_tokens < 600 else max_new_tokens,
                       temperature, seed if temperature > 0 else None)
        t = re.sub(r"<think>.*?</think>", "", t, flags=re.S).strip()
        if max_new_tokens <= 10:  # short answers: keep what a 10-token local run could have produced
            t = " ".join(t.split("\n")[0].split()[:5])
        return t


def get_lm(spec):
    return APILM(spec[4:]) if spec.startswith("api:") else LM(spec)
