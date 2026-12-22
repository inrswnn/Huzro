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
    """Same interface as LM, served by an OpenAI-compatible router.

    yes_prob asks all questions for one context in a single call (numbered list) and returns 1, 0 or 0.5 (unparsed).
    A file-locked limiter shares each key's request budget across processes; several keys (one per line) are used
    round-robin."""
    # The router's chat-completions address comes from LM_API_URL (for example https://ai.huzro.com/v1/chat/completions).
    PER_KEY_PER_MIN = 34  # the router also caps the account at 180 a minute

    def __init__(self, model):
        import os
        self.model = model
        self.URL = os.environ["LM_API_URL"]
        self.keys = [k.strip() for k in open(os.environ.get("LM_KEY_FILE", os.path.expanduser("~/.lm_api_key"))) if k.strip()]
        self.usage = {"calls": 0, "prompt_tokens": 0, "completion_tokens": 0, "failed": 0}

    def _slot(self):
        """Block until some key has a free slot in the last 60 s; return that key."""
        import fcntl, json as _j, time as _t
        while True:
            with open("/tmp/lm_api_rate.lock", "a+") as f:
                fcntl.flock(f, fcntl.LOCK_EX)
                f.seek(0)
                try:
                    st = _j.loads(f.read() or "{}")
                except Exception:
                    st = {}
                now = _t.time()
                for k in self.keys:
                    h = [x for x in st.get(k[-6:], []) if now - x < 60]
                    if len(h) < self.PER_KEY_PER_MIN:
                        h.append(now)
                        st[k[-6:]] = h
                        f.seek(0); f.truncate(); f.write(_j.dumps(st))
                        return k
                    st[k[-6:]] = h
                f.seek(0); f.truncate(); f.write(_j.dumps(st))
            _t.sleep(0.5)

    def _call(self, messages, max_tokens, temperature=0.0, seed=None, tries=8):
        import time as _t
        import requests
        body = {"model": self.model, "messages": messages, "max_tokens": max_tokens, "temperature": temperature}
        if seed is not None:
            body["seed"] = seed
        for a in range(tries):
            key = self._slot()
            try:
                r = requests.post(self.URL, headers={"Authorization": "Bearer " + key}, json=body, timeout=240)
                if r.status_code == 200:
                    d = r.json()
                    u = d.get("usage") or {}
                    self.usage["calls"] += 1
                    self.usage["prompt_tokens"] += u.get("prompt_tokens", 0) or 0
                    self.usage["completion_tokens"] += u.get("completion_tokens", 0) or 0
                    return (d["choices"][0]["message"].get("content") or "").strip()
                _t.sleep(3 * (a + 1))
            except Exception:
                _t.sleep(3 * (a + 1))
        self.usage["failed"] += 1
        return ""

    def _msgs(self, system, user):
        return ([{"role": "system", "content": system}] if system else []) + [{"role": "user", "content": user}]

    def yes_prob(self, system, context, questions):
        qs = "\n".join(f"{i + 1}. {q}" for i, q in enumerate(questions))
        t = self._call(self._msgs(system, context + "\n\nQuestions:\n" + qs +
                                  f"\n\nAnswer each question with Yes or No only, one per line, as: 1. Yes"), 1200)
        t = re.sub(r"<think>.*?</think>", "", t, flags=re.S)
        ans = {}
        for line in t.splitlines():
            mm = re.match(r"\s*\**\s*(\d+)\s*[.):\-]\s*\**\s*(yes|no)\b", line, re.I)
            if mm:
                ans.setdefault(int(mm.group(1)), mm.group(2).lower())
        return [1.0 if ans.get(i + 1) == "yes" else 0.0 if ans.get(i + 1) == "no" else 0.5 for i in range(len(questions))]

    def generate(self, system, user, max_new_tokens=80, temperature=0.0, seed=0):
        t = self._call(self._msgs(system, user), max(max_new_tokens, 1200), temperature, seed if temperature > 0 else None)
        t = re.sub(r"<think>.*?</think>", "", t, flags=re.S).strip()
        if max_new_tokens <= 10:  # short answers: keep what a 10-token local run could have produced
            t = " ".join(t.split("\n")[0].split()[:5])
        return t


def get_lm(spec):
    return APILM(spec[4:]) if spec.startswith("api:") else LM(spec)
