"""Small helper around a local chat model: yes/no scoring with a cached prefix, and short generation."""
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
