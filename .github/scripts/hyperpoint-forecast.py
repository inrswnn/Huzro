#!/usr/bin/env python3
"""Forecasts from Kronos, an open model of candlesticks (MIT licence, github.com/shiyu-coder/Kronos). Runs on a plain processor.
usage: forecast.py KRONOS_FOLDER OUTDIR          writes OUTDIR/forecast.json: many possible paths per market, summed up as bands, and how earlier forecasts turned out."""
import json, os, sys, time, urllib.request
import numpy as np, torch
sys.path.insert(0, sys.argv[1]); from model import Kronos, KronosTokenizer
PATHS, LOOK = 24, 360; torch.set_num_threads(os.cpu_count() or 2)
def load(name="small"): t = KronosTokenizer.from_pretrained("NeoQuasar/Kronos-Tokenizer-" + ("2k" if name == "mini" else "base")).eval(); return t, Kronos.from_pretrained("NeoQuasar/Kronos-" + name).eval()
def stamp(ms):
    d = np.asarray(ms, dtype="datetime64[ms]"); day = d.astype("datetime64[D]"); mon = d.astype("datetime64[M]"); mi = (d - day).astype("timedelta64[m]").astype(int)
    return np.stack([mi % 60, mi // 60, (day.astype(int) + 3) % 7, (day - mon.astype("datetime64[D]")).astype(int) + 1, mon.astype(int) % 12 + 1], 1).astype(np.float32)
def pick(l, p):
    q = torch.softmax(l, -1); s, i = torch.sort(q, descending=True); c = torch.cumsum(s, -1); s[(c - s) > p] = 0; return i.gather(1, torch.multinomial(s / s.sum(-1, keepdim=True), 1))
@torch.inference_mode()
def paths(tok, mod, bars, ms, step, n, count=PATHS, p=0.9):
    """[bars]: rows of open, high, low, close, volume. Gives count x n x 4 prices."""
    b = np.asarray(bars, dtype=np.float64)[-LOOK:]; x = np.c_[b, b[:, 4] * b[:, :4].mean(1)]; m, s = x.mean(0), x.std(0); z = np.clip((x - m) / (s + 1e-5), -5, 5).astype(np.float32); t0 = np.asarray(ms)[-LOOK:]; st = stamp(np.r_[t0, t0[-1] + step * np.arange(1, n + 1)]); X = torch.from_numpy(z)[None].repeat(count, 1, 1); S = torch.from_numpy(st)[None].repeat(count, 1, 1)
    a, c = tok.encode(X, half=True); k = X.shape[1]
    for i in range(n):
        lo = max(0, a.shape[1] - 512); l1, ctx = mod.decode_s1(a[:, lo:], c[:, lo:], S[:, lo:a.shape[1]]); u = pick(l1[:, -1], p); v = pick(mod.decode_s2(ctx, u)[:, -1], p); a, c = torch.cat([a, u], 1), torch.cat([c, v], 1)
    lo = max(0, a.shape[1] - 512); return (tok.decode([a[:, lo:], c[:, lo:]], half=True)[:, -n:].numpy() * (s + 1e-5) + m)[:, :, :4]
def ask(body):
    for k in range(5):
        try:
            with urllib.request.urlopen(urllib.request.Request("https://api.hyperliquid.xyz/info", json.dumps(body).encode(), {"content-type": "application/json"}), timeout=30) as r: return json.load(r)
        except Exception:
            if k == 4: raise
            time.sleep(3 * (k + 1))
MARKETS = "BTC ETH SOL HYPE XRP DOGE BNB ZEC xyz:GOLD xyz:SILVER xyz:BRENTOIL xyz:SP500 xyz:XYZ100 xyz:NVDA xyz:TSLA".split(); FRAMES = {"1h": (36e5, 24), "4h": (144e5, 30)}
def band(q, px): return [[round(float(v), 6 if px < 1 else 4 if px < 100 else 1) for v in np.quantile(q, w, axis=0)] for w in (0.1, 0.25, 0.5, 0.75, 0.9)]
def main(out):
    try: was = json.load(open(os.path.join(out, "forecast.json")))
    except Exception: was = {}
    now = time.time() * 1000; tok, mod = load("small"); l, past = [], was.get("past", [])
    for tf, (step, n) in FRAMES.items():
        if tf == "4h" and any(x["tf"] == "4h" and now - x["t"] < 2 * step for x in was.get("l", [])): l += [x for x in was["l"] if x["tf"] == "4h"]; continue
        for m in MARKETS:
            try:
                r = ask({"type": "candleSnapshot", "req": {"coin": m, "interval": tf, "startTime": int(now - step * (LOOK + 60)), "endTime": int(now)}}); r = [x for x in r if x["t"] + step <= now]; time.sleep(.3)
                if len(r) < 200: print("  short", m, tf, len(r)); continue
                t0 = time.time(); q = paths(tok, mod, [[float(x[k]) for k in "ohlcv"] for x in r], [x["t"] for x in r], int(step), n); c = q[:, :, 3]; px = float(r[-1]["c"]); up = float((c[:, -1] > px).mean()); w = band(c, px)
                l.append({"id": m, "tf": tf, "t": r[-1]["t"] + int(step), "px": px, "n": n, "up": round(up, 3), "b": w}); past.append({"id": m, "tf": tf, "t": r[-1]["t"] + int(step), "end": r[-1]["t"] + int(step) * (n + 1), "px": px, "up": round(up, 3), "lo": w[0][-1], "hi": w[4][-1], "mid": w[2][-1]}); print(m, tf, round(up, 2), round(time.time() - t0, 1), "s", flush=True)
            except Exception as e: print("  no", m, tf, repr(e)[:120])
    # How earlier forecasts turned out, once their time has passed.
    for m in {x["id"] for x in past if "r" not in x and x["end"] <= now}:
        due = [x for x in past if x["id"] == m and "r" not in x and x["end"] <= now]; r = ask({"type": "candleSnapshot", "req": {"coin": m, "interval": "1h", "startTime": int(min(x["end"] for x in due) - 72e5), "endTime": int(now)}}); time.sleep(.3)
        for x in due:
            k = [y for y in r if y["t"] + 36e5 <= x["end"]]
            if k: x["r"] = float(k[-1]["c"])
    if len(l) < 5: raise SystemExit("too few")
    json.dump({"at": int(now), "l": l, "past": past[-4000:]}, open(os.path.join(out, "forecast.json"), "w"), separators=(",", ":")); print("ok", len(l), len(past))
def check(out, m, tf="1h", every=36, most=110):
    """The same forecast made at many past moments, only from what was known then, next to what happened."""
    step, n = FRAMES[tf]; now = time.time() * 1000; r = [x for x in ask({"type": "candleSnapshot", "req": {"coin": m, "interval": tf, "startTime": int(now - step * 4990), "endTime": int(now)}}) if x["t"] + step <= now]; tok, mod = load("small"); o = []
    B, T = [[float(x[k]) for k in "ohlcv"] for x in r], [x["t"] for x in r]; at = list(range(len(r) - n - 1, LOOK, -every))[:most]
    for i in at:
        q = paths(tok, mod, B[: i + 1], T[: i + 1], int(step), n, 16)[:, -1, 3]; px = B[i][3]; o.append({"t": T[i], "px": px, "up": round(float((q > px).mean()), 3), "lo": float(np.quantile(q, .1)), "mid": float(np.median(q)), "hi": float(np.quantile(q, .9)), "r": B[i + n][3], "sd": float(np.std(np.diff(np.log([b[3] for b in B[max(0, i - 336): i + 1]]))))})
        json.dump({"id": m, "tf": tf, "l": o}, open(os.path.join(out, f"check-{m.replace(':', '_')}-{tf}.json"), "w")); print(m, len(o), flush=True)
if __name__ == "__main__": os.makedirs(sys.argv[2], exist_ok=True); check(sys.argv[2], sys.argv[4]) if len(sys.argv) > 4 else main(sys.argv[2])
