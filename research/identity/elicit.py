"""Elicitation sessions: the owner answers scenarios (choice + reason) and value questions in their own words.
Each session is split once, at random, into answers that enter the vault (recorded, confirmed by the owner) and
answers held out as test keys. The split is fixed when the session is stored and never changed.
  python3 elicit.py add <owner_dir> <session.json>   store a session, split it, rebuild vault_extra.json
  python3 elicit.py status <owner_dir>               how many answers are in the vault and held out
Answers stay in <owner_dir> (private); nothing here is committed."""
import json, os, random, sys, hashlib

def load(p, default):
    return json.load(open(p)) if os.path.exists(p) else default

def add(owner_dir, session_path):
    s = json.load(open(session_path)); d = os.path.join(owner_dir, "elicitation"); os.makedirs(d, exist_ok=True)
    sid = s["session"]; out = os.path.join(d, f"session{sid}.json")
    if os.path.exists(out): raise SystemExit(f"session {sid} already stored; its split is fixed")
    rng = random.Random(int(hashlib.sha256(f"huzro-elicit-{sid}".encode()).hexdigest()[:8], 16))
    scen = [a for a in s["answers"] if a["type"] == "scenario"]
    held = set(a["id"] for a in rng.sample(scen, len(scen) // 2))  # half of the scenarios are held out
    for a in s["answers"]: a["split"] = "test" if a["id"] in held else "vault"
    json.dump(s, open(out, "w"), ensure_ascii=False, indent=1)
    rebuild(owner_dir)

def rebuild(owner_dir):
    """vault_extra.json = what the owner stated directly: people (kept) + every non-held-out elicitation answer."""
    p = os.path.join(owner_dir, "run", "vault_extra.json"); x = load(p, {"people": [], "records": []})
    x["records"] = [r for r in x["records"] if not str(r.get("loc", "")).startswith("elicitation:")]
    d = os.path.join(owner_dir, "elicitation")
    for f in sorted(os.listdir(d)):
        s = json.load(open(os.path.join(d, f)))
        for a in s["answers"]:
            if a["split"] != "vault": continue
            kind = {"scenario": "DECISION", "value": "VALUE", "boundary": "BOUNDARY", "continuity": "CONTINUITY"}[a["type"]]
            text = f"{a['question']} -> {a.get('choice', '')} {a['answer']}".strip()
            x["records"].append({"kind": kind, "text": text, "key": f"elicit:{s['session']}:{a['id']}", "val": a.get("choice") or a["answer"],
                                 "loc": f"elicitation:{s['session']}:{a['id']}", "at": s.get("at")})
    json.dump(x, open(p, "w"), ensure_ascii=False, indent=1)

def status(owner_dir):
    d = os.path.join(owner_dir, "elicitation"); v = t = 0
    for f in sorted(os.listdir(d)):
        s = json.load(open(os.path.join(d, f)))
        v += sum(a["split"] == "vault" for a in s["answers"]); t += sum(a["split"] == "test" for a in s["answers"])
    print({"sessions": len(os.listdir(d)), "in_vault": v, "held_out": t})

if __name__ == "__main__":
    {"add": lambda: add(sys.argv[2], sys.argv[3]), "status": lambda: status(sys.argv[2])}[sys.argv[1]]()
