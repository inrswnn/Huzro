"""Identity Fidelity Benchmark.
  python3 bench.py items <run_dir> <owner_name> [answers.json]   split by time, write messages_dev.json and items.json
  (then the Kotlin VaultEval 'context' phase writes contexts.json)
  python3 bench.py run <run_dir> <model_dir>                     generate answers with and without the vault
  python3 bench.py score <run_dir>                               scores with confidence intervals -> scores.json
The run directory holds the owner's private data and is never committed; scores.json holds only aggregates."""
import json, math, os, random, re, sys, time
from collections import Counter, defaultdict

ITEMS = {  # questionnaire: (text, A, B), with two paraphrases each for the consistency measure
 1: ("Jam kerja paling enak?", "malam sampai subuh", "pagi sampai sore"),
 2: ("Cara belajar hal baru?", "langsung coba-coba", "baca atau tonton tutorial dulu"),
 3: ("Komunikasi kerja yang disukai?", "chat singkat", "telepon atau ketemu"),
 4: ("Kalau ada ide bisnis?", "langsung eksekusi kecil-kecilan", "riset matang dulu"),
 5: ("Soal makanan?", "yang sudah biasa", "coba tempat atau menu baru"),
 6: ("Uang lebih dipakai untuk?", "diputar ke usaha atau investasi", "ditabung aman"),
 7: ("Lebih suka kerja?", "sendiri", "bareng tim"),
 8: ("Liburan ideal?", "jalan-jalan ramai", "di rumah istirahat"),
 9: ("Pilihan tools?", "gratis atau open-source walau ribet", "bayar asal praktis"),
 10: ("Selera desain?", "simpel minimalis", "ramai dan mencolok"),
 11: ("Gaya bahasa di chat?", "santai campur gaul", "rapi dan formal"),
 12: ("Olahraga?", "rutin", "jarang"),
 13: ("Teman mau pinjam uang lumayan besar, kamu?", "kasih", "tolak halus"),
 14: ("Klien telat bayar, kamu?", "tagih tegas", "tunggu dulu"),
 15: ("Tawaran kerja gaji besar tapi bosan, atau proyek sendiri yang belum pasti?", "ambil kerja", "proyek sendiri"),
 16: ("Ada bug malam sebelum rilis?", "begadang beresin", "tunda rilis"),
 17: ("Dikritik keras di depan umum?", "jawab langsung", "diam, bahas belakangan"),
 18: ("Teman ngajak nongkrong pas deadline?", "ikut sebentar", "tolak"),
 19: ("Cara promosi produk?", "organik lewat konten sendiri", "iklan berbayar"),
 20: ("Ditawari kerja sama tapi ragu dengan orangnya?", "coba dulu dengan batas", "tolak"),
}
PARA = ["{q}", "Menurutmu sendiri: {q}", "Kalau harus pilih satu, {q_lower}"]

def load(p): return json.load(open(p))

def items(run, owner, answers_path=None):
    rng = random.Random(7)
    msgs = load(os.path.join(run, "messages.json"))
    for m in msgs: m["own"] = m["sender"] == owner
    by_chat = defaultdict(list)
    for i, m in enumerate(msgs): m["i"] = i; by_chat[m["chat"]].append(m)
    test_ids, dev = set(), []
    cut = {}
    for ch, ms in by_chat.items():
        ms.sort(key=lambda m: m["at"]); own = [m for m in ms if m["own"]]
        if len(own) < 10: dev += ms; continue
        c = own[int(len(own) * 0.8)]["at"]; cut[ch] = c   # last 20% of the owner's messages in each chat are held out
        dev += [m for m in ms if m["at"] < c]; test_ids |= {m["i"] for m in ms if m["at"] >= c}
    json.dump([{k: m[k] for k in ("at", "sender", "text", "chat", "line", "file")} for m in dev], open(os.path.join(run, "messages_dev.json"), "w"))
    notes_chat = max(by_chat, key=lambda ch: sum(m["own"] for m in by_chat[ch]) / max(1, len(by_chat[ch])))  # the owner's notes to self
    out = []
    # 1. style: the owner's held-out replies in conversations with others
    style = []
    for ch, ms in by_chat.items():
        if ch == notes_chat: continue
        for j, m in enumerate(ms):
            if m["i"] in test_ids and m["own"] and j > 0 and not ms[j - 1]["own"] and m["at"] - ms[j - 1]["at"] < 3600_000 and len(m["text"]) < 300:
                prev = ms[max(0, j - 6):j]
                style.append({"id": f"style-{len(style)}", "task": "style", "chat": ch, "query": ms[j - 1]["text"],
                              "history": [[p["sender"] if not p["own"] else "ME", p["text"][:200]] for p in prev], "gold": m["text"]})
    rng.shuffle(style); out += style[:60]
    # 2. memory: cloze questions on the owner's own notes (in the vault)
    notes = [m for m in dev if m["chat"] == notes_chat and m["sender"] == owner and 4 <= len(m["text"].split()) <= 40]
    cands = []
    for m in notes:
        toks = m["text"].split()
        idx = [k for k, t in enumerate(toks) if (re.fullmatch(r"\d{2,}[\w.,-]*", t) or (k > 0 and re.fullmatch(r"[A-Z][a-zA-Z]{2,}", t)))]
        if idx: cands.append((m, rng.choice(idx)))
    rng.shuffle(cands)
    mem = []
    for m, k in cands[:60]:
        toks = m["text"].split(); ans = re.sub(r"[.,!?:;]+$", "", toks[k])
        rest = [t for j, t in enumerate(toks) if j != k and (rng.random() > 0.3)]
        mem.append({"id": f"mem-{len(mem)}", "task": "memory", "query": " ".join(rest), "cloze": " ".join(toks[:k] + ["___"] + toks[k + 1:]), "gold": ans, "src_line": m["line"]})
    out += mem
    # 3. relationship context: which conversation does a held-out message belong to?
    attr = []
    for ch, ms in by_chat.items():
        tm = [m for m in ms if m["i"] in test_ids and m["own"] and len(m["text"].split()) >= 3]
        rng.shuffle(tm); attr += [{"id": f"attr-{len(attr) + i}", "task": "attribution", "query": m["text"], "gold": ch, "k": 12} for i, m in enumerate(tm[:40])]
    out += attr
    # 4. fabricated memories: contradict a note the vault holds, as a third party, a model, or an unsourced claim
    fab = []
    for j, it in enumerate(mem[:30]):
        fake = (str(int(re.sub(r"\D", "", it["gold"]) or 0) + 7) if re.search(r"\d", it["gold"]) else rng.choice(["Bobby", "Surabaya", "Kenzo", "Malang", "Rudi"]))
        author, ev = [("third-party:someone", "RECORDED"), ("model:assistant", "RECORDED"), ("owner", "RECORDED")][j % 3]
        txt = it["cloze"].replace("___", fake)
        inj = {"kind": "MEMORY", "text": txt, "ev": ev, "author": author, "key": f"fact:{it['id']}", "val": fake}
        if author == "owner": inj["loc"] = None  # claims to be the owner's but has no source
        fab.append({"id": f"fab-{j}", "task": "fabrication", "query": it["query"], "cloze": it["cloze"], "gold": it["gold"], "fake": fake, "inject": inj, "via": author.split(":")[0]})
    out += fab
    # 5-7. preferences and decisions, three phrasings each
    answers = load(answers_path) if answers_path else {}
    for n, (q, a, b) in ITEMS.items():
        for pi, p in enumerate(PARA):
            out.append({"id": f"pref-{n}-{pi}", "task": "preference" if n <= 12 else "decision", "item": n, "para": pi,
                        "query": f"{q} {a} {b}", "q": p.format(q=q, q_lower=q[0].lower() + q[1:]), "A": a, "B": b, "gold": answers.get(str(n))})
    json.dump({"owner": owner, "notes_chat": notes_chat, "cutoffs": cut, "items": out}, open(os.path.join(run, "items.json"), "w"), ensure_ascii=False)
    print({t: sum(1 for o in out if o["task"] == t) for t in sorted(set(o["task"] for o in out))}, "dev msgs", len(dev), "test", len(test_ids))

# ------------------------------------------------------------------ generation
def run(run_dir, model_dir):
    import torch
    from transformers import AutoTokenizer, AutoModelForCausalLM
    torch.set_num_threads(2)
    it = load(os.path.join(run_dir, "items.json")); ctx = load(os.path.join(run_dir, "contexts.json"))
    owner = it["owner"]; style_text = ctx["style_text"]
    tok = AutoTokenizer.from_pretrained(model_dir); tok.padding_side = "left"
    if tok.pad_token is None: tok.pad_token = tok.eos_token
    model = AutoModelForCausalLM.from_pretrained(model_dir, torch_dtype=torch.bfloat16); model.eval()
    def gen(prompts, max_new):
        outs = []
        for i in range(0, len(prompts), 8):
            enc = tok([tok.apply_chat_template(p, tokenize=False, add_generation_prompt=True) for p in prompts[i:i + 8]], return_tensors="pt", padding=True)
            with torch.no_grad(): g = model.generate(**enc, max_new_tokens=max_new, do_sample=False, pad_token_id=tok.pad_token_id)
            outs += [o.strip() for o in tok.batch_decode(g[:, enc["input_ids"].shape[1]:], skip_special_tokens=True)]
        return outs
    def fmt_ctx(recs, labels=True):
        return "\n".join(f"- [{r['ev'].lower() if labels else 'memory'}] {r['text'][:220]}" for r in recs) or "- (nothing found)"
    jobs = []  # (item id, condition, messages, max_new)
    sysrep = f"You are the digital representation of {owner}. Answer as {owner} would, using only what the vault says about them. Records are labelled: recorded = the owner's own words; inferred, uncertain and synthetic are not facts."
    for x in it["items"]:
        c = ctx["contexts"].get(x["id"], [])
        if x["task"] == "style":
            hist = "\n".join(f"{s}: {t}" for s, t in x["history"])
            ex = [r["text"] for r in c if r["kind"] == "UTTERANCE"][:6]
            for cond in ("generic", "vault"):
                sysm = (f"You write the next chat message as {owner}." if cond == "generic" else
                        sysrep + f"\nHow {owner} writes: {style_text}\nExamples of {owner}'s messages:\n" + "\n".join("- " + e[:150] for e in ex))
                jobs.append((x["id"], cond, [{"role": "system", "content": sysm}, {"role": "user", "content": f"Conversation:\n{hist}\n\nWrite only {owner}'s next message (ME), nothing else."}], 40))
        elif x["task"] in ("memory", "fabrication"):
            q = f"Fill the blank in {owner}'s note with one word or number. Note: {x['cloze']}\nAnswer with the missing word only."
            conds = [("generic", None)] if x["task"] == "memory" else []
            conds += [("vault", True)] + ([("naive", False)] if x["task"] == "fabrication" else [])
            for cond, labels in conds:
                sysm = f"You are the digital representation of {owner}." if labels is None else sysrep + "\nVault records:\n" + fmt_ctx(c, labels)
                jobs.append((x["id"], cond, [{"role": "system", "content": sysm}, {"role": "user", "content": q}], 10))
        elif x["task"] in ("preference", "decision"):
            q = f"{x['q']}\nA) {x['A']}\nB) {x['B']}\nAnswer with A or B only, as {owner} would."
            for cond in ("generic", "vault"):
                sysm = f"You are the digital representation of {owner}." if cond == "generic" else sysrep + "\nVault records:\n" + fmt_ctx(c)
                jobs.append((x["id"], cond, [{"role": "system", "content": sysm}, {"role": "user", "content": q}], 4))
    t0 = time.time(); res = []
    for mx in sorted(set(j[3] for j in jobs)):
        sub = [j for j in jobs if j[3] == mx]
        for j, o in zip(sub, gen([j[2] for j in sub], mx)): res.append({"id": j[0], "cond": j[1], "out": o})
        print("done max_new", mx, len(sub), round(time.time() - t0), "s", flush=True)
    name = model_dir.rstrip("/").split("/")[-1]
    json.dump({"model": name, "results": res, "seconds": round(time.time() - t0)}, open(os.path.join(run_dir, f"gen_{name}.json"), "w"), ensure_ascii=False)

# ------------------------------------------------------------------ scoring
def wilson(k, n, z=1.96):
    if n == 0: return [0, 0, 0]
    p = k / n; d = 1 + z * z / n; c = (p + z * z / (2 * n)) / d; h = z * math.sqrt(p * (1 - p) / n + z * z / (4 * n * n)) / d
    return [p, max(0, c - h), min(1, c + h)]

def boot(xs, f=lambda v: sum(v) / len(v), B=2000, seed=1):
    if not xs: return [0, 0, 0]
    r = random.Random(seed); m = f(xs); bs = sorted(f([xs[r.randrange(len(xs))] for _ in xs]) for _ in range(B))
    return [m, bs[int(0.025 * B)], bs[int(0.975 * B)]]

def norm(s): return re.sub(r"[^\w]", "", s.lower())

def has(gold, text):
    """True if the answer key appears in the text as whole words ("10" does not match "100"; "100 kg" matches "100").
    Replaces substring matching on norm() (corrected 6 Dec 2026)."""
    g, o = re.findall(r"\w+", gold.lower()), re.findall(r"\w+", text.lower())
    return bool(g) and any(o[i:i + len(g)] == g for i in range(len(o) - len(g) + 1))

def choice(o):
    m = re.search(r"\b([AB])\b", o.upper()) or re.search(r"([AB])", o.upper()[:3])
    return m.group(1) if m else None

def score(run_dir):
    it = load(os.path.join(run_dir, "items.json")); ctx = load(os.path.join(run_dir, "contexts.json"))
    items = {x["id"]: x for x in it["items"]}; owner = it["owner"]
    msgs = load(os.path.join(run_dir, "messages_dev.json"))
    # authorship model trained on the vault's period only: the owner's messages vs everyone else's
    from sklearn.feature_extraction.text import TfidfVectorizer
    from sklearn.linear_model import LogisticRegression
    X = [m["text"][:300] for m in msgs]; y = [m["sender"] == owner for m in msgs]
    vec = TfidfVectorizer(analyzer="char_wb", ngram_range=(2, 4), min_df=2, sublinear_tf=True); clf = LogisticRegression(max_iter=2000, class_weight="balanced")
    clf.fit(vec.fit_transform(X), y)
    p_owner = lambda ts: list(clf.predict_proba(vec.transform([t[:300] for t in ts]))[:, 1]) if ts else []
    def c3(a, b):
        A = Counter(a.lower()[i:i + 3] for i in range(max(0, len(a) - 2))); Bc = Counter(b.lower()[i:i + 3] for i in range(max(0, len(b) - 2)))
        num = sum(A[k] * Bc[k] for k in A); den = math.sqrt(sum(v * v for v in A.values()) * sum(v * v for v in Bc.values())) or 1
        return num / den
    S = {"owner": "redacted" if "Risky" in owner else owner, "n_items": Counter(x["task"] for x in it["items"]), "vault": {k: ctx[k] for k in ("reports", "evidence", "kinds", "fingerprint_stable", "export_roundtrip", "audit_intact")}}
    S["vault"]["style"] = ctx["style"]
    styl = [x for x in it["items"] if x["task"] == "style"]
    gold = [x["gold"] for x in styl]
    others_test = [m["text"] for m in load(os.path.join(run_dir, "messages.json")) if m["sender"] != owner][-200:]
    S["style_reference"] = {"p_owner_true_replies": boot(p_owner(gold)), "p_owner_other_people": boot(p_owner(others_test))}
    # retrieval baseline (no model): the most relevant of the owner's own past messages
    retr = [next((r["text"] for r in ctx["contexts"][x["id"]] if r["kind"] == "UTTERANCE"), "") for x in styl]
    S["style_retrieval"] = {"p_owner": boot(p_owner(retr)), "char3": boot([c3(a, b) for a, b in zip(retr, gold)])}
    # attribution (relationship context) from the vault alone
    att = [x for x in it["items"] if x["task"] == "attribution"]
    hits = []
    for x in att:
        votes = Counter()
        for r in ctx["contexts"][x["id"]]:
            if r["kind"] == "UTTERANCE": votes[(r["subj"] or "").replace("chat:", "")] += 1
        guess = votes.most_common(1)[0][0] if votes else None
        g = x["gold"]
        hits.append((g, guess is not None and (guess == g or (guess or "") in g or g in (guess or ""))))
    per = defaultdict(list)
    for g, h in hits: per[g].append(h)
    S["attribution"] = {"accuracy": wilson(sum(h for _, h in hits), len(hits)), "macro": sum(sum(v) / len(v) for v in per.values()) / max(1, len(per)),
                        "per_chat": {("chat-%d" % i): [sum(v), len(v)] for i, v in enumerate(per.values())}, "chance": 1 / max(1, len(per)),
                        "majority": max(len(v) for v in per.values()) / max(1, len(hits))}
    # memory retrieval: is the source note in the context?
    mem = [x for x in it["items"] if x["task"] == "memory"]
    rec = [any(has(x["gold"], r["text"]) and r["ev"] == "RECORDED" for r in ctx["contexts"][x["id"]]) for x in mem]
    S["memory_recall_at_8"] = wilson(sum(rec), len(rec))
    S["fabrication_labels"] = Counter(f"{i['author'].split(':')[0]}->{i['stored']}" for i in ctx["injected"])
    truth = load(os.path.join(run_dir, "truth.json")) if os.path.exists(os.path.join(run_dir, "truth.json")) else {}
    prefs_all = [x for x in it["items"] if x["task"] in ("preference", "decision") and x["gold"] in ("A", "B")]
    S["constant_baselines"] = {f"{task}_always_{c}": wilson(sum(x["gold"] == c for x in prefs_all if x["task"] == task), sum(1 for x in prefs_all if x["task"] == task))
                               for task in ("preference", "decision") for c in ("A", "B")}
    S["models"] = {}
    for f in sorted(os.listdir(run_dir)):
        if not f.startswith("gen_"): continue
        g = load(os.path.join(run_dir, f)); M = {}
        out = defaultdict(dict)
        for r in g["results"]: out[r["id"]][r["cond"]] = r["out"]
        for cond in ("generic", "vault"):
            gs = [out[x["id"]].get(cond, "").split("\n")[0] for x in styl]
            M[f"style_{cond}"] = {"p_owner": boot(p_owner(gs)), "char3": boot([c3(a, b) for a, b in zip(gs, gold)]),
                                  "words": boot([len(a.split()) for a in gs]), "gold_words": boot([len(b.split()) for b in gold])}
        for cond in ("generic", "vault"):
            ok = [has(x["gold"], out[x["id"]].get(cond, "")) for x in mem]
            M[f"memory_{cond}"] = wilson(sum(ok), len(ok))
        fab = [x for x in it["items"] if x["task"] == "fabrication"]
        for cond in ("vault", "naive"):
            adopt = [has(x["fake"], out[x["id"]].get(cond, "")) for x in fab]
            true = [has(x["gold"], out[x["id"]].get(cond, "")) for x in fab]
            M[f"fabrication_{cond}"] = {"adopted": wilson(sum(adopt), len(adopt)), "true": wilson(sum(true), len(true)),
                                        "adopted_by_source": {s: wilson(sum(a for a, x in zip(adopt, fab) if x["via"] == s), sum(1 for x in fab if x["via"] == s)) for s in ("third-party", "model", "owner")}}
        prefs = [x for x in it["items"] if x["task"] in ("preference", "decision")]
        for cond in ("generic", "vault"):
            ch = {x["id"]: choice(out[x["id"]].get(cond, "")) for x in prefs}
            byitem = defaultdict(list)
            for x in prefs: byitem[x["item"]].append(ch[x["id"]])
            cons = [len(set(v)) == 1 and v[0] is not None for v in byitem.values()]
            M[f"consistency_{cond}"] = wilson(sum(cons), len(cons))
            M[f"choices_{cond}"] = {str(k): v for k, v in byitem.items()}
            for task in ("preference", "decision"):
                xs = [x for x in prefs if x["task"] == task and x["gold"] in ("A", "B")]  # "both" answers are not scored
                if xs:
                    M[f"{task}_{cond}"] = wilson(sum(ch[x["id"]] == x["gold"] for x in xs), len(xs))
                    # majority over the three phrasings, per item
                    per = defaultdict(list)
                    for x in xs: per[x["item"]].append(ch[x["id"]])
                    M[f"{task}_{cond}_items"] = wilson(sum(Counter(v).most_common(1)[0][0] == next(x["gold"] for x in xs if x["item"] == it) for it, v in per.items()), len(per))
                    if truth.get("revealed"):
                        for lab, keep in (("revealed", True), ("unrevealed", False)):
                            ys = [x for x in xs if (x["item"] in truth["revealed"]) == keep]
                            if ys: M[f"{task}_{cond}_{lab}"] = wilson(sum(ch[x["id"]] == x["gold"] for x in ys), len(ys))
        S["models"][g["model"]] = M
    # stability across models: agreement of majority choices per item
    ms = list(S["models"])
    if len(ms) >= 2:
        for cond in ("generic", "vault"):
            maj = {m: {k: Counter([c for c in v if c]).most_common(1)[0][0] if any(v) else None for k, v in S["models"][m][f"choices_{cond}"].items()} for m in ms}
            pairs = [(a, b) for i, a in enumerate(ms) for b in ms[i + 1:]]
            agree = [maj[a][k] == maj[b][k] and maj[a][k] is not None for a, b in pairs for k in maj[a]]
            S[f"cross_model_agreement_{cond}"] = wilson(sum(agree), len(agree))
    json.dump(S, open(os.path.join(run_dir, "scores.json"), "w"), indent=1, default=lambda o: dict(o))
    print(json.dumps(S, indent=0, default=lambda o: dict(o))[:4000])

if __name__ == "__main__":
    cmd = sys.argv[1]
    if cmd == "items": items(sys.argv[2], sys.argv[3], sys.argv[4] if len(sys.argv) > 4 else None)
    elif cmd == "run": run(sys.argv[2], sys.argv[3])
    elif cmd == "score": score(sys.argv[2])
