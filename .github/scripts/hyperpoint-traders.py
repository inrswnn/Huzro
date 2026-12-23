"""Picks Hyperliquid traders worth watching, from the exchange's own public leaderboard. Runs once a day. Everything it reads is public; it holds no key.
Usage: python3 traders.py out.json [how many to look into]"""
import json, math, sys, time, urllib.request as R
API = "https://api.hyperliquid.xyz/info"; spent = []

def ask(body, cost, tries=5):
    while True:
        now = time.time(); spent[:] = [x for x in spent if x[0] > now - 60]
        if sum(x[1] for x in spent) + cost <= 1000: break
        time.sleep(0.5)
    spent.append((time.time(), cost))
    for n in range(tries):
        try: return json.loads(R.urlopen(R.Request(API, data=json.dumps(body).encode(), headers={"content-type": "application/json"}), timeout=30).read())
        except Exception as e:
            if n == tries - 1: raise
            time.sleep(4 * (n + 1))

def main(out, look):
    rows = json.loads(R.urlopen(R.Request("https://stats-data.hyperliquid.xyz/Mainnet/leaderboard", headers={"user-agent": "Mozilla/5.0"}), timeout=180).read())["leaderboardRows"]; pool = []
    for l in rows:
        w = {k: {a: float(b) for a, b in v.items()} for k, v in l["windowPerformances"]}; v = float(l["accountValue"]); m, a = w["month"], w["allTime"]
        # Enough money, ahead over the month and over its life, active this week, and not a machine that turns its money over all day.
        if v >= 1e5 and m["pnl"] > 2e4 and a["pnl"] > 2e5 and w["week"]["vlm"] > 0 and m["roi"] > 0.03 and m["vlm"] / v < 100: pool.append((l["ethAddress"].lower(), l.get("displayName") or "", v, w))
    pool.sort(key=lambda r: -(math.log10(r[3]["allTime"]["pnl"]) + 2 * min(r[3]["month"]["roi"], 0.6))); got = []
    for a, name, v, w in pool[:look]:
        try:
            p = dict(ask({"type": "portfolio", "user": a}, 20)); q = p["month"]; pn = [float(x[1]) for x in q["pnlHistory"]]; av = [float(x[1]) for x in q["accountValueHistory"]]
            if len(pn) < 8: continue
            top = max(max(av), 1); peak = -1e18; dd = 0
            for x in pn: peak = max(peak, x); dd = max(dd, peak - x)
            dd = dd / top; t0 = int(time.time() * 1000) - 7 * 86400000; f = ask({"type": "userFillsByTime", "user": a, "startTime": t0, "aggregateByTime": True}, 60)
            if not f or dd > 0.35: continue
            days = max((f[-1]["time"] - f[0]["time"]) / 864e5, 1) if len(f) >= 1990 else 7; rate = len(f) / days
            if rate > 300: continue
            shut = [float(x["closedPnl"]) for x in f if float(x["closedPnl"])]; coins = {}
            for x in f:
                if not x["coin"].startswith("@") and "/" not in x["coin"]: coins[x["coin"]] = coins.get(x["coin"], 0) + float(x["px"]) * float(x["sz"])
            if not coins: continue
            # Someone who almost never closes at a loss is usually sitting on losses instead: averaging down, or a grid.
            if len(shut) >= 20 and sum(1 for x in shut if x > 0) / len(shut) >= 0.97: continue
            step = (len(pn) - 1) / 23; line = [pn[round(i * step)] for i in range(24)]; lo, hi = min(line), max(line)
            got.append({"a": a, "n": name[:40], "v": round(v), "p": [round(w[k]["pnl"]) for k in ("day", "week", "month", "allTime")], "r": [round(w[k]["roi"], 4) for k in ("day", "week", "month", "allTime")], "dd": round(dd, 3), "f": round(rate, 1), "win": round(sum(1 for x in shut if x > 0) / len(shut), 2) if len(shut) >= 5 else None, "c": [round((x - lo) / ((hi - lo) or 1) * 99) for x in line], "t": sorted(coins, key=lambda c: -coins[c])[:3]})
        except Exception as e: print("skip", a, e, file=sys.stderr)
    score = lambda x: math.log10(x["p"][3]) + 2 * min(x["r"][2], 0.6) - 3 * x["dd"] + (0.3 if x["p"][1] > 0 else 0); got.sort(key=lambda x: -score(x))
    if len(got) < 30: raise SystemExit(f"only {len(got)} traders passed; keeping the old list")
    json.dump({"at": int(time.time() * 1000), "of": len(rows), "l": got[:120]}, open(out, "w"), separators=(",", ":")); print(len(pool), "in the pool,", len(got), "passed")
main(sys.argv[1], int(sys.argv[2]) if len(sys.argv) > 2 else 220)
