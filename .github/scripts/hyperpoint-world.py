#!/usr/bin/env python3
"""World data for Hyperpoint, gathered from public sources and written as small files.
usage: world.py OUTDIR [slow|news]   (slow: yields, economy, positions, ships, companies; news: headlines)
A part that fails keeps its last good file: the caller starts from the files already published."""
import csv, datetime as D, email.utils, gzip, html, io, json, os, re, sys, time, zipfile, urllib.parse, urllib.request, xml.etree.ElementTree as X
OUT, WHAT = sys.argv[1], (sys.argv[2] if len(sys.argv) > 2 else "slow"); UA = "Hyperpoint by Huzro (hyperpoint.huzro.com) admin@huzro.com"; TODAY = D.date.today()
def get(u, tries=4, wait=3, ua=UA):
    for n in range(tries):
        try:
            with urllib.request.urlopen(urllib.request.Request(u, headers={"User-Agent": ua, "Accept-Encoding": "gzip"}), timeout=60) as r: b = r.read(); return gzip.decompress(b) if r.headers.get("Content-Encoding") == "gzip" else b
        except Exception as e:
            if n == tries - 1: raise
            time.sleep(wait * (n + 1) ** 2)
def put(name, o): o["at"] = int(time.time() * 1000); s = json.dumps(o, separators=(",", ":"), ensure_ascii=False); open(os.path.join(OUT, name + ".json"), "w").write(s); print(name, len(s))
def part(name, f):
    try: put(name, f())
    except Exception as e: print("SKIPPED", name, repr(e)[:200]); FAILED.append(name)
FAILED = []
def fred(s, since="2000-01-01"):
    r = []
    for x in csv.reader(io.StringIO(get(f"https://fred.stlouisfed.org/graph/fredgraph.csv?id={s}&cosd={since}").decode())):
        try: r.append((x[0], float(x[1])))
        except (ValueError, IndexError): pass
    if not r: raise ValueError("empty " + s)
    time.sleep(.4); return r
# --- Treasury yields: one line a week since 2000, and every day of the last year
TEN = [("1M", "DGS1MO"), ("3M", "DGS3MO"), ("6M", "DGS6MO"), ("1Y", "DGS1"), ("2Y", "DGS2"), ("3Y", "DGS3"), ("5Y", "DGS5"), ("7Y", "DGS7"), ("10Y", "DGS10"), ("20Y", "DGS20"), ("30Y", "DGS30")]
def yields():
    m = {}
    for k, s in TEN:
        for d, v in fred(s): m.setdefault(d, {})[k] = v
    days = sorted(d for d in m if len(m[d]) >= 8); year = str(TODAY - D.timedelta(days=370)); keep, wk = [], None
    for d in days:
        w = D.date.fromisoformat(d).isocalendar()[:2]
        if d >= year or w != wk: keep.append(d)
        wk = w
    return {"t": [k for k, _ in TEN], "d": keep, "v": [[m[d].get(k) for k, _ in TEN] for d in keep]}
# --- The economy, from public agencies
ECO = [("rate", "DFF", "w"), ("sofr", "SOFR", "w"), ("y2", "DGS2", "w"), ("y10", "DGS10", "w"), ("gap", "T10Y2Y", "w"), ("real", "DFII10", "w"), ("hope", "T10YIE", "w"), ("usd", "DTWEXBGS", "w"), ("stress", "NFCI", "w"), ("fed", "WALCL", "w"), ("tga", "WTREGEN", "w"), ("rrp", "RRPONTSYD", "w"), ("m2", "M2SL", "yoy"), ("cpi", "CPIAUCSL", "yoy"), ("core", "PCEPILFE", "yoy"), ("jobless", "UNRATE", "m"), ("jobs", "PAYEMS", "diff"), ("claims", "ICSA", "w"), ("wti", "DCOILWTICO", "w"), ("brent", "DCOILBRENTEU", "w"), ("gas", "DHHNGSP", "w"), ("pump", "GASREGW", "w"), ("eur", "DEXUSEU", "w"), ("jpy", "DEXJPUS", "w")]
def economy():
    o = {}
    for k, s, how in ECO:
        try: l = fred(s, str(TODAY - D.timedelta(days=365 * 7)))
        except Exception as e: print("  no", s, repr(e)[:80]); continue
        if how == "yoy": l = [(l[i][0], round((l[i][1] / l[i - 12][1] - 1) * 100, 2)) for i in range(12, len(l))]
        elif how == "diff": l = [(l[i][0], round(l[i][1] - l[i - 1][1], 1)) for i in range(1, len(l))]
        elif how == "w" and len(l) > 400:
            n = len(l) - 1; l = [l[i] for i in range(n % 5, n + 1, 5)]
        l = [x for x in l if x[0] >= str(TODAY - D.timedelta(days=365 * 5 + 20))]; o[k] = {"d": [x[0] for x in l], "v": [round(x[1], 4) for x in l]}
    if len(o) < 15: raise ValueError("too few")
    return {"s": o}
# --- Who holds futures: the weekly report of the CFTC
COT = [("GOLD", "xyz:GOLD", "GOLD - COMMODITY EXCHANGE INC."), ("SILVER", "xyz:SILVER", "SILVER - COMMODITY EXCHANGE INC."), ("COPPER", "xyz:COPPER", "COPPER- #1 - COMMODITY EXCHANGE INC."), ("PLATINUM", "xyz:PLATINUM", "PLATINUM - NEW YORK MERCANTILE EXCHANGE"), ("PALLADIUM", "xyz:PALLADIUM", "PALLADIUM - NEW YORK MERCANTILE EXCHANGE"), ("WTI", "xyz:CL", "WTI-PHYSICAL - NEW YORK MERCANTILE EXCHANGE"), ("BRENT", "xyz:BRENTOIL", "BRENT LAST DAY - NEW YORK MERCANTILE EXCHANGE"), ("NATGAS", "xyz:NATGAS", "NAT GAS NYME - NEW YORK MERCANTILE EXCHANGE"), ("GASOLINE", "", "GASOLINE RBOB - NEW YORK MERCANTILE EXCHANGE"), ("CORN", "", "CORN - CHICAGO BOARD OF TRADE"), ("WHEAT", "", "WHEAT-SRW - CHICAGO BOARD OF TRADE"), ("SOYBEANS", "", "SOYBEANS - CHICAGO BOARD OF TRADE"), ("COFFEE", "", "COFFEE C - ICE FUTURES U.S."), ("COCOA", "", "COCOA - ICE FUTURES U.S."), ("SUGAR", "", "SUGAR NO. 11 - ICE FUTURES U.S.")]
TFF = [("BTC", "BTC", "BITCOIN - CHICAGO MERCANTILE EXCHANGE"), ("ETH", "ETH", "ETHER CASH SETTLED - CHICAGO MERCANTILE EXCHANGE"), ("SOL", "SOL", "SOL - CHICAGO MERCANTILE EXCHANGE"), ("S&P 500", "xyz:SP500", "E-MINI S&P 500 - CHICAGO MERCANTILE EXCHANGE"), ("NASDAQ 100", "xyz:XYZ100", "NASDAQ MINI - CHICAGO MERCANTILE EXCHANGE"), ("RUSSELL 2000", "", "RUSSELL E-MINI - CHICAGO MERCANTILE EXCHANGE"), ("NIKKEI", "xyz:JP225", "NIKKEI STOCK AVERAGE - CHICAGO MERCANTILE EXCHANGE"), ("VIX", "", "VIX FUTURES - CBOE FUTURES EXCHANGE"), ("EUR", "xyz:EUR", "EURO FX - CHICAGO MERCANTILE EXCHANGE"), ("JPY", "xyz:JPY", "JAPANESE YEN - CHICAGO MERCANTILE EXCHANGE"), ("GBP", "xyz:GBP", "BRITISH POUND - CHICAGO MERCANTILE EXCHANGE"), ("DOLLAR", "", "USD INDEX - ICE FUTURES U.S."), ("US 2Y", "", "UST 2Y NOTE - CHICAGO BOARD OF TRADE"), ("US 10Y", "", "UST 10Y NOTE - CHICAGO BOARD OF TRADE"), ("US BOND", "xyz:TLT", "UST BOND - CHICAGO BOARD OF TRADE")]
def soda(tab, name, cols): return json.loads(get(f"https://publicreporting.cftc.gov/resource/{tab}.json?" + urllib.parse.urlencode({"$select": "report_date_as_yyyy_mm_dd,open_interest_all," + ",".join(cols), "$where": "market_and_exchange_names='" + name.replace("'", "''") + "' AND report_date_as_yyyy_mm_dd > '" + str(TODAY - D.timedelta(days=365 * 3 + 30)) + "'", "$order": "report_date_as_yyyy_mm_dd", "$limit": "400"})))
def holders():
    o = []
    for tab, l, cols, g in (("72hh-3qpy", COT, ["m_money_positions_long_all", "m_money_positions_short_all"], "m"), ("gpe5-46if", TFF, ["lev_money_positions_long", "lev_money_positions_short", "asset_mgr_positions_long", "asset_mgr_positions_short"], "f")):
        for n, i, name in l:
            r = soda(tab, name, cols); time.sleep(.25)
            if len(r) < 20: print("  few", n, len(r)); continue
            o.append({"n": n, "id": i, "g": g, "d": [x["report_date_as_yyyy_mm_dd"][:10] for x in r], "l": [int(float(x.get(cols[0]) or 0)) for x in r], "s": [int(float(x.get(cols[1]) or 0)) for x in r], "oi": [int(float(x["open_interest_all"])) for x in r], **({"a": [int(float(x.get(cols[2]) or 0) - float(x.get(cols[3]) or 0)) for x in r]} if g == "f" else {})})
    if len(o) < 20: raise ValueError("too few")
    return {"l": o}
# --- Ships through the narrow places and into oil ports: IMF PortWatch
PW = "https://services9.arcgis.com/weJ1QsnbMYJlCHdG/arcgis/rest/services/"
def arc(tab, where, fields, order):
    out = []
    while True:
        r = json.loads(get(PW + tab + "/FeatureServer/0/query?" + urllib.parse.urlencode({"where": where, "outFields": fields, "orderByFields": order, "resultOffset": len(out), "resultRecordCount": 1000, "f": "json"})))
        if "features" not in r: raise ValueError(str(r)[:120])
        out += [f["attributes"] for f in r["features"]]
        if len(r["features"]) < 1000 and not r.get("exceededTransferLimit"): return out
        if not r["features"]: return out
GATES = [1, 2, 3, 4, 5, 6, 7, 8, 9, 11, 12, 14, 15, 19, 22, 28]
PORTS = ["Ras Tanura", "Fujairah", "Houston", "Rotterdam", "Singapore", "Corpus Christi", "Novorossiysk", "Ningbo", "Qingdao", "Port Hedland", "Santos", "Richards Bay", "Ras Laffan", "Jebel Ali", "Shanghai", "Los Angeles-Long Beach", "Primorsk", "Basrah", "Kharg Island", "Khor Fakkan", "Khawr Fakkan", "Sohar", "Suhar"]
def ships():
    since = str(TODAY - D.timedelta(days=740)); g = {}
    for x in arc("Daily_Chokepoints_Data", "date >= DATE '" + since + "' AND portid IN (" + ",".join(f"'chokepoint{i}'" for i in GATES) + ")", "date,portid,portname,n_total,n_tanker,n_container,n_dry_bulk,capacity_tanker", "date,portid"): g.setdefault(x["portid"], []).append(x)
    place = {x["portid"]: x for x in arc("PortWatch_chokepoints_database", "1=1", "portid,portname,lat,lon", "portid")}; o = []
    for k in (f"chokepoint{i}" for i in GATES):
        l = sorted(g.get(k, []), key=lambda x: str(x["date"]))
        if len(l) < 300: print("  few", k, len(l)); continue
        p = place[k]; o.append({"k": k, "n": l[-1]["portname"], "at": [round(p["lon"], 3), round(p["lat"], 3)], "from": str(l[0]["date"])[:10], "all": [x["n_total"] for x in l], "oil": [x["n_tanker"] for x in l], "box": [x["n_container"] for x in l], "dry": [x["n_dry_bulk"] for x in l], "cap": [round((x["capacity_tanker"] or 0) / 1000) for x in l]})
    ports = []
    try:
        names = arc("PortWatch_ports_database", " OR ".join("portname LIKE '" + n.replace("'", "''") + "%'" for n in PORTS), "portid,portname,country,lat,lon", "portid")
        ids = {x["portid"]: x for x in names}; q = {}
        for x in arc("Daily_Ports_Data", "date >= DATE '" + str(TODAY - D.timedelta(days=370)) + "' AND portid IN (" + ",".join("'" + i + "'" for i in ids) + ")", "date,portid,portcalls,portcalls_tanker,import,export", "date,portid"): q.setdefault(x["portid"], []).append(x)
        for i, l in q.items():
            l.sort(key=lambda x: str(x["date"])); p = ids[i]; ports.append({"n": p["portname"], "c": p["country"], "at": [round(p["lon"], 3), round(p["lat"], 3)], "from": str(l[0]["date"])[:10], "all": [x["portcalls"] for x in l], "oil": [x["portcalls_tanker"] for x in l], "in": [round((x["import"] or 0) / 1000) for x in l], "out": [round((x["export"] or 0) / 1000) for x in l]})
    except Exception as e: print("  ports", repr(e)[:160])
    if len(o) < 10: raise ValueError("too few")
    return {"gates": o, "ports": ports}
# --- Companies: what they told the SEC
FIRMS = "NVDA AAPL MSFT GOOGL AMZN META TSLA AVGO ORCL AMD INTC MU PLTR NFLX COIN MSTR HOOD CRCL CRWV NBIS IREN SMCI DELL QCOM AMAT LRCX MRVL WDC SNDK LITE COHR GLW IBM NOW CRWD PANW SNOW APP RDDT RBLX COST LLY MRNA HIMS CVX BE GEV RKLB RIVN GME EBAY BX DKNG TTWO BMNR ACN HPE CSCO".split()
TAGS = {"rev": ["RevenueFromContractWithCustomerExcludingAssessedTax", "Revenues", "RevenueFromContractWithCustomerIncludingAssessedTax", "SalesRevenueNet", "RevenuesNetOfInterestExpense"], "net": ["NetIncomeLoss", "ProfitLoss"], "eps": ["EarningsPerShareDiluted", "EarningsPerShareBasicAndDiluted"], "capex": ["PaymentsToAcquirePropertyPlantAndEquipment", "PaymentsToAcquireProductiveAssets", "PaymentsToAcquireOtherPropertyPlantAndEquipment"], "cfo": ["NetCashProvidedByUsedInOperatingActivities"], "bond": ["ProceedsFromIssuanceOfLongTermDebt", "ProceedsFromIssuanceOfSeniorLongTermDebt", "ProceedsFromDebtNetOfIssuanceCosts", "ProceedsFromIssuanceOfDebt", "ProceedsFromIssuanceOfDebtNetOfIssuanceCosts", "ProceedsFromDebtMaturingInMoreThanThreeMonths", "ProceedsFromNotesPayable", "ProceedsFromIssuanceOfSecuredDebt"], "rd": ["ResearchAndDevelopmentExpense"], "op": ["OperatingIncomeLoss"], "gross": ["GrossProfit"]}
def quarters(facts, tags, unit):
    """Quarter by quarter, taking year-to-date figures apart."""
    best = {}
    for t in tags:
        u = facts.get(t, {}).get("units", {}).get(unit, []); m = {}
        for x in u:
            if "start" in x: k = (x["start"], x["end"]); m[k] = x if k not in m or x["filed"] >= m[k]["filed"] else m[k]
        q = {}; by = {}
        for (s, e), x in m.items():
            n = (D.date.fromisoformat(e) - D.date.fromisoformat(s)).days
            if 80 <= n <= 100: q[e] = x["val"]
            by.setdefault(s, []).append((e, n, x["val"]))
        if unit == "USD" or unit == "USD/shares":
            for s, l in by.items():
                l.sort()
                for a, b in zip(l, l[1:]):
                    if 80 <= b[1] - a[1] <= 100 and b[0] not in q: q[b[0]] = b[2] - a[2]
        for e, v in q.items(): best.setdefault(e, v)
    return best
def firms():
    cik = {x["ticker"]: x["cik_str"] for x in json.loads(get("https://www.sec.gov/files/company_tickers.json")).values()}; o = []
    for t in FIRMS:
        if t not in cik: print("  no cik", t); continue
        try: j = json.loads(get(f"https://data.sec.gov/api/xbrl/companyfacts/CIK{cik[t]:010d}.json"))
        except Exception as e: print("  no facts", t, repr(e)[:60]); continue
        time.sleep(.2); f = j["facts"].get("us-gaap", {}); q = {k: quarters(f, v, "USD/shares" if k == "eps" else "USD") for k, v in TAGS.items()}; ends = sorted(q["rev"] or q["net"])[-14:]
        if len(ends) < 4 or ends[-1] < str(TODAY - D.timedelta(days=300)): print("  old", t, ends[-1:]); continue
        def last(tag, unit="USD", ns=f):
            l = ns.get(tag, {}).get("units", {}).get(unit, []); return max(l, key=lambda x: (x["end"], x["filed"])) if l else None
        def points(*tags):
            """Balance sheet figures at each quarter's end; the first name that has the date wins."""
            m = {}
            for k in tags:
                for x in f.get(k, {}).get("units", {}).get("USD", []): m.setdefault(x["end"], {}).setdefault(k, x["val"])
            return [next((round(m[e][k] / 1e6, 1) for k in tags if k in m.get(e, {})), None) for e in ends]
        old = str(TODAY - D.timedelta(days=400)); sh = last("EntityCommonStockSharesOutstanding", "shares", j["facts"].get("dei", {})); pick = lambda *a: next((x["val"] for x in (last(k) for k in a) if x and x["end"] > old), None)
        d = last("WeightedAverageNumberOfDilutedSharesOutstanding", "shares")
        o.append({"t": t, "n": re.sub(r"[,.]? (Inc|INC|Corp|CORP|Corporation|Company|CORPORATION|/DE/|\\DE\\|Ltd|plc|N\.V)\.?/?.*$", "", j["entityName"]).strip().title() if j["entityName"].isupper() else j["entityName"], "cik": cik[t], "sh": max(sh["val"] if sh and sh["end"] > old else 0, d["val"] if d and d["end"] > old else 0) or None, "cash": pick("CashCashEquivalentsAndShortTermInvestments", "CashAndCashEquivalentsAtCarryingValue"), "debt": pick("LongTermDebtNoncurrent", "LongTermDebt", "LongTermDebtAndCapitalLeaseObligations"), "q": ends, "owe": points("LongTermDebtNoncurrent", "LongTermDebtAndCapitalLeaseObligations", "LongTermDebt", "DebtInstrumentCarryingAmount"), "hand": points("CashCashEquivalentsAndShortTermInvestments", "CashAndCashEquivalentsAtCarryingValue"), **{k: [(round(v[e] / 1e6, 1) if k != "eps" else round(v[e], 2)) if e in v else None for e in ends] for k, v in q.items() if any(e in v for e in ends)}})
    if len(o) < 30: raise ValueError("too few")
    return {"l": o}
# --- What the Fed's members expect, four times a year
def fed():
    ds = sorted(set(re.findall(r"fomcprojtabl(\d{8})\.htm", get("https://www.federalreserve.gov/monetarypolicy/fomccalendars.htm").decode("utf-8", "replace"))))[-5:]; o = []
    for d in ds:
        h = get(f"https://www.federalreserve.gov/monetarypolicy/fomcprojtabl{d}.htm").decode("utf-8", "replace"); T = [[[html.unescape(re.sub(r"<[^>]+>", "", c)).strip() for c in re.findall(r"<t[hd][^>]*>(.*?)</t[hd]>", r, re.S)] for r in re.findall(r"<tr.*?</tr>", t, re.S)] for t in re.findall(r"<table.*?</table>", h, re.S)]
        ys = T[0][1]; n = next((i for i in range(1, len(ys)) if ys[i] == ys[0]), 5); ys = ys[:n]; num = lambda x: float(x) if re.fullmatch(r"-?\d+(\.\d+)?", x) else None; med = {}
        for r in T[0][2:]:
            for k, w in (("gdp", "Change in real GDP"), ("jobless", "Unemployment rate"), ("pce", "PCE inflation"), ("core", "Core PCE inflation"), ("rate", "Federal funds rate")):
                if r and r[0].startswith(w) and k not in med: med[k] = [num(x) for x in r[1:1 + n]]
        dots = next(t for t in T if t and t[0] and t[0][0].startswith("Midpoint of target range")); o.append({"d": f"{d[:4]}-{d[4:6]}-{d[6:]}", "y": ys, "med": med, "dots": [[float(r[0]), [int(x) if x.isdigit() else 0 for x in r[1:]]] for r in dots[1:] if len(r) > 1 and any(x.isdigit() for x in r[1:])], "dy": dots[0][1:]}); time.sleep(.5)
    if len(o) < 2 or not o[-1]["dots"]: raise ValueError("no dots")
    return {"l": o}
# --- Ten-year government yields around the world, by month
def lands():
    o = {}
    for k, s in (("US", "IRLTLT01USM156N"), ("DE", "IRLTLT01DEM156N"), ("FR", "IRLTLT01FRM156N"), ("IT", "IRLTLT01ITM156N"), ("ES", "IRLTLT01ESM156N"), ("GB", "IRLTLT01GBM156N"), ("JP", "IRLTLT01JPM156N")):
        l = fred(s, "2005-01-01"); o[k] = {"d": [x[0][:7] for x in l], "v": [round(x[1], 3) for x in l]}
    return {"s": o}
# --- What it costs to rent a graphics chip for an hour: the middle of the open offers on Vast.ai, kept day by day
GPU = [("H100", ["H100 SXM", "H100 PCIE", "H100 NVL"]), ("H200", ["H200", "H200 NVL"]), ("B200", ["B200"]), ("A100", ["A100 SXM4", "A100 PCIE", "A100X"]), ("RTX 4090", ["RTX 4090"]), ("RTX 5090", ["RTX 5090"])]
def rent():
    try: was = json.load(open(os.path.join(OUT, "rent.json")))["s"]
    except Exception: was = {}
    day = f"{D.datetime.now(D.timezone.utc):%Y-%m-%d}"; ok = 0
    for k, names in GPU:
        q = {"gpu_name": {"in": names}, "rentable": {"eq": True}, "rented": {"eq": False}, "type": "on-demand", "order": [["dph_total", "asc"]], "limit": 800}
        try: l = json.loads(get("https://console.vast.ai/api/v0/bundles/?" + urllib.parse.urlencode({"q": json.dumps(q)})))["offers"]
        except Exception as e: print("  no", k, repr(e)[:80]); continue
        p = sorted(x["dph_base"] / x["num_gpus"] for x in l if x.get("num_gpus") and x.get("dph_base", 0) > 0 and x.get("gpu_name") in names); time.sleep(1.5)
        if len(p) < 3: print("  few", k, len(p)); continue
        r = was.setdefault(k, {"d": [], "v": [], "lo": [], "n": []})
        if r["d"] and r["d"][-1] == day:
            for f in ("d", "v", "lo", "n"): r[f].pop()
        r["d"].append(day); r["v"].append(round(p[len(p) // 2], 3)); r["lo"].append(round(p[len(p) // 10], 3)); r["n"].append(len(p)); ok += 1
    if not ok: raise ValueError("nothing")
    return {"s": was}
# --- Fear: what insurance against a fall costs, for days up to a year, and how many buy it. Cboe's public files
def cboe(k):
    r = []
    for l in get(f"https://cdn.cboe.com/api/global/us_indices/daily_prices/{k}_History.csv").decode("utf-8", "replace").splitlines()[1:]:
        c = l.split(",")
        try: m, d, y = c[0].split("/"); r.append((f"{y}-{m}-{d}", float(c[-1])))
        except Exception: continue
    if len(r) < 100: raise ValueError(k)
    return r
def fear():
    ks = ["VIX9D", "VIX", "VIX3M", "VIX6M", "VIX1Y", "VXTLT", "SKEW", "VVIX"]; a = {k: dict(cboe(k)) for k in ks}; days = sorted(a["VIX"])[-780:]; o = {"d": days, "s": {k: [a[k].get(d) for d in days] for k in ks}}; h = sorted(a["VIX"].values()); z = a["VIX"][days[-1]]; o["rank"] = round(sum(v <= z for v in h) / len(h), 3)
    try: pc = json.load(open(os.path.join(OUT, "fear.json")))["pc"]
    except Exception: pc = {"d": [], "all": [], "index": [], "stock": []}
    todo = [d for d in days[-90:] if d not in pc["d"]]
    for d in todo:
        try:
            r = {x["name"]: float(x["value"]) for x in json.loads(get(f"https://cdn.cboe.com/data/us/options/market_statistics/daily/{d}_daily_options"))["ratios"]}; row = [r.get("TOTAL PUT/CALL RATIO"), r.get("INDEX PUT/CALL RATIO"), r.get("EQUITY PUT/CALL RATIO")]
        except Exception: continue
        if all(row): pc["d"].append(d); [pc[k].append(v) for k, v in zip(("all", "index", "stock"), row)]
        time.sleep(.2)
    i = sorted(range(len(pc["d"])), key=lambda q: pc["d"][q])[-400:]; o["pc"] = {k: [v[q] for q in i] for k, v in pc.items()}; return o
# --- Inflation taken apart: what each kind of spending costs against a year ago and at the pace of the last three months
PARTS = [("shelter", "CUSR0000SAH1"), ("rent", "CUSR0000SEHA"), ("owner", "CUSR0000SEHC"), ("home", "CUSR0000SAF11"), ("out", "CUSR0000SEFV"), ("energy", "CPIENGSL"), ("fuel", "CUSR0000SETB01"), ("power", "CUSR0000SEHF01"), ("newcar", "CUSR0000SETA01"), ("usedcar", "CUSR0000SETA02"), ("insure", "CUSR0000SETE"), ("air", "CUSR0000SETG01"), ("clothes", "CPIAPPSL"), ("care", "CUSR0000SAM2"), ("drugs", "CUSR0000SAM1"), ("play", "CPIRECSL"), ("school", "CUSR0000SAE1"), ("phone", "CUSR0000SAE2"), ("hotel", "CUSR0000SEHB"), ("own", "CUSR0000SAG1")]
def inflation():
    def row(sid):
        l = fred(sid, "2019-01-01"); m = {d[:7]: v for d, v in l}; ks = sorted(m); back = lambda k, n: m.get(f"{(int(k[:4]) * 12 + int(k[5:]) - 1 - n) // 12}-{(int(k[:4]) * 12 + int(k[5:]) - 1 - n) % 12 + 1:02d}"); y = [round((m[k] / back(k, 12) - 1) * 100, 2) if back(k, 12) else None for k in ks]; z = ks[-1]; t = back(z, 3); return ks, y, round(((m[z] / t) ** 4 - 1) * 100, 1) if t else None
    o = {"d": None, "all": None, "core": None, "l": []}
    for k, sid in (("all", "CPIAUCSL"), ("core", "CPILFESL")):
        d, y, q = row(sid); o["d"] = o["d"] or d; o[k] = {"y": y, "q": q}
    n = len(o["d"])
    for k, sid in PARTS:
        try: d, y, q = row(sid); m = dict(zip(d, y)); o["l"].append({"k": k, "y": [m.get(x) for x in o["d"]], "q": q})
        except Exception as e: print("  no", k, repr(e)[:80])
        time.sleep(.3)
    keep = 40; o["d"] = o["d"][-keep:]; [o[k].update(y=o[k]["y"][-keep:]) for k in ("all", "core")]; [x.update(y=x["y"][-keep:]) for x in o["l"]]
    if len(o["l"]) < 12: raise ValueError("parts")
    return o
# --- What came after: the S&P 500 since 1975 and the Nasdaq-100 since 1986, counted from every event of a kind
def tuesday(y): d = D.date(y, 11, 2); return d + D.timedelta(days=(1 - d.weekday()) % 7)
def history():
    P = {"spx": cboe("SPX"), "ndx": fred("NASDAQ100", "1986-01-01")}; vix = cboe("VIX"); H = [1, 5, 10, 20, 40, 63, 126, 252]; o = {"h": H, "e": {}}
    def first(l, on, quiet=252):
        r, last = [], -9999
        for i in range(len(l)):
            if on(i):
                if i - last > quiet: r.append(l[i][0])
                last = i
        return r
    pk = 0; dd = []
    for _, v in P["spx"]: pk = max(pk, v); dd.append(1 - v / pk)
    E = {"mid": [str(tuesday(y)) for y in range(1978, TODAY.year + 1, 4)], "pres": [str(tuesday(y)) for y in range(1976, TODAY.year + 1, 4)], "bear": first(P["spx"], lambda i: dd[i] >= .2), "panic": first(vix, lambda i: vix[i][1] >= 40)}
    for k, l in E.items():
        o["e"][k] = {}
        for m, p in P.items():
            ds = [x[0] for x in p]; rows = []
            for d in l:
                i = next((j for j in range(len(ds)) if ds[j] >= d), None)
                if i is None or (i == 0 and d < ds[0]): continue
                path = [round((p[j][1] / p[i][1] - 1) * 100, 1) for j in range(i, min(i + 253, len(p)))]; rows.append({"d": ds[i], "r": [path[h] if h < len(path) else None for h in H], "low": min(path), "path": path[::4]})
            o["e"][k][m] = rows
    o["any"] = {m: [round(sum(p[i + h][1] > p[i][1] for i in range(len(p) - h)) / (len(p) - h), 3) for h in H] for m, p in P.items()}; o["mid"] = {m: [round(sorted((p[i + h][1] / p[i][1] - 1) * 100 for i in range(len(p) - h))[(len(p) - h) // 2], 1) for h in H] for m, p in P.items()}; return o
# --- News: what is being written, by subject, from GDELT's open 15-minute files. Titles and links only.
SUB = {"oil": r"crude|oil price|\bopec\b|\bbrent\b|\bwti\b|oil tanker|refiner(y|ies)|oil (supply|output|demand|futures|market|export)", "ships": r"hormuz|suez|red sea|panama canal|bab[ -]el|shipping (lane|route|rate|compan|traffic)|container ship|houthi|freight rate|oil tanker", "gold": r"gold (price|rate|futures|rall|hits|slips|rises|falls|climbs|steadies|surges|eases|edges|demand|reserve)|bullion|silver price|precious metal", "fed": r"federal reserve|\bfed\b.*(rate|cut|hike|chair|minutes|official|polic)|interest rate|treasury yield|rate (cut|hike)|central bank|\becb\b|bank of (japan|england)|inflation (data|report|rate|rise|fall|cool|eas)|bond yield|jobs report|payrolls", "crypto": r"bitcoin|\bbtc\b|ethereum|crypto|stablecoin|solana", "chips": r"nvidia|semiconductor|\btsmc\b|\basml\b|chipmaker|ai chip|\bhbm\b|micron|sk hynix", "spend": r"data cent(er|re)s?\b|hyperscaler|ai (spending|investment|infrastructure|boom|bubble)|capital expenditure|openai|anthropic", "stocks": r"stock market|wall street|nasdaq|s&p 500|dow jones|stocks (rise|fall|slip|climb|rally|slump|drop|gain|end|close|open|surge|tumble)|equit(y|ies) (market|rall|sell)", "food": r"(wheat|corn|soybean|coffee|cocoa|sugar|grain|rice|palm oil)s? (price|futures|export|crop|harvest|market|output|rall|supply)", "gas": r"natural gas|\blng\b|gas price|gas (supply|storage|export)", "trade": r"tariff|trade (war|deal|talks|tension)|export (control|curb|ban)|sanction"}
SUB = {k: re.compile(v, re.I) for k, v in SUB.items()}; NOT = re.compile(r"horoscope|personal loan|\bEMI\b|credit card|gold loan|FD rate|fixed deposit|how to watch|recipe|obituar|lottery|quiz|crossword|fantasy|shares (sold|acquired|bought) by|stake in|price target|short interest|insider|lowers position|raises position|boosts (stake|holdings)|trims (stake|holdings)|\bNYSE:|NASDAQ:", re.I)
TOP = {d: 3 for d in "reuters.com apnews.com bbc.com bbc.co.uk cnbc.com bloomberg.com ft.com wsj.com aljazeera.com theguardian.com nytimes.com washingtonpost.com economist.com nikkei.com asia.nikkei.com spglobal.com".split()} | {d: 2 for d in "marketwatch.com barrons.com fortune.com forbes.com cnn.com npr.org politico.com axios.com scmp.com straitstimes.com channelnewsasia.com cna.com businessinsider.com finance.yahoo.com investing.com fxstreet.com kitco.com mining.com oilprice.com rigzone.com gcaptain.com splash247.com hellenicshippingnews.com lloydslist.com seatrade-maritime.com maritime-executive.com coindesk.com cointelegraph.com decrypt.co theblock.co techcrunch.com theverge.com arstechnica.com tomshardware.com theregister.com datacenterdynamics.com agweb.com world-grain.com naturalgasintel.com lngprime.com economictimes.indiatimes.com livemint.com business-standard.com business-times.com.sg thejakartapost.com en.antaranews.com france24.com dw.com euronews.com cbsnews.com nbcnews.com abcnews.go.com foxbusiness.com thehill.com time.com zawya.com arabnews.com thenationalnews.com japantimes.co.jp koreaherald.com koreatimes.co.kr taipeitimes.com seekingalpha.com benzinga.com".split()}
FEED = [("Federal Reserve", "fed", "https://www.federalreserve.gov/feeds/press_all.xml"), ("ECB", "fed", "https://www.ecb.europa.eu/rss/press.html"), ("EIA", "oil", "https://www.eia.gov/rss/todayinenergy.xml"), ("SEC", "stocks", "https://www.sec.gov/news/pressreleases.rss")]
def tidy(s): return re.sub(r"\s+", " ", re.sub(r"\s+([,.:;?!%])", r"\1", html.unescape(html.unescape(s)))).strip()
def gkg(t):
    """Every English article of one quarter of an hour: (title, link, site)."""
    z = zipfile.ZipFile(io.BytesIO(get(f"http://data.gdeltproject.org/gdeltv2/{t:%Y%m%d%H%M}00.gkg.csv.zip", tries=2))); r = []
    for l in z.read(z.namelist()[0]).decode("utf-8", "replace").split("\n"):
        c = l.split("\t")
        if len(c) > 26 and (m := re.search(r"<PAGE_TITLE>(.*?)</PAGE_TITLE>", c[26])): r.append((tidy(m[1]), c[4], c[3]))
    return r
def quarter(t): return t.replace(minute=t.minute // 15 * 15, second=0, microsecond=0)
def news():
    try: was = json.load(open(os.path.join(OUT, "news.json")))
    except Exception: was = {}
    now = quarter(D.datetime.now(D.timezone.utc)); ms = lambda t: int(t.timestamp() * 1000); l = {x["u"]: x for x in was.get("l", []) if ms(now) - x["at"] < 1728e5 and not x.get("own")}; seen = was.get("seen", 0); got = 0
    for i in range(1, 25 if not seen else 13):
        t = now - D.timedelta(minutes=15 * i)
        if ms(t) <= seen: break
        try: rows = gkg(t)
        except Exception: continue
        got += 1
        for title, u, s in rows:
            r = TOP.get(s, 0)
            if not r or len(title) < 28 or NOT.search(title) or not u.startswith("http"): continue
            title = re.sub(r"^(Arab News|Watch|Video|Opinion)\s*[|:]\s*", "", title); title = re.sub(r"\s+[|\-–—]\s+[^|\-–—]{2,40}$", "", title)[:180]
            for k, x in SUB.items():
                if x.search(title): l.setdefault(u, {"k": k, "t": title, "u": u, "s": s, "at": ms(t), "r": r}); break
    names, keep, n = set(), [], {}
    for x in sorted(l.values(), key=lambda x: (-(x["at"] // 216e5), -x.get("r", 1), -x["at"])):
        a = " ".join(sorted(set(re.findall(r"[a-z]{4,}", x["t"].lower())))[:7])
        if a in names or n.get(x["k"], 0) >= 24 or n.get(x["s"], 0) >= 9: continue
        names.add(a); n[x["k"]] = n.get(x["k"], 0) + 1; n[x["s"]] = n.get(x["s"], 0) + 1; keep.append(x)
    # How much is written about each subject: the same four moments of every day, counted out of all articles.
    w = was.get("w") or {}; days = 75
    for b in range(days, -1, -1):
        d = (now - D.timedelta(days=b)).replace(hour=0, minute=0); k = f"{d:%Y-%m-%d}"; c = w.get(k, {"h": [], "n": 0})
        for h in (0, 6, 12, 18):
            t = d + D.timedelta(hours=h)
            if h in c["h"] or t > now - D.timedelta(minutes=20) or (b > 1 and k in w and len(c["h"]) >= 3): continue
            try: rows = gkg(t)
            except Exception: continue
            c["h"].append(h); c["n"] += len(rows)
            for title, _, _ in rows:
                for q, x in SUB.items():
                    if x.search(title): c[q] = c.get(q, 0) + 1
        if c["n"]: w[k] = c
    w = {k: w[k] for k in sorted(w)[-days:]}
    for s, k, u in FEED:
        try:
            for x in X.fromstring(get(u)).iter():
                if x.tag.split("}")[-1] != "item": continue
                c = {y.tag.split("}")[-1]: (y.text or "").strip() for y in x}
                try: at = email.utils.parsedate_to_datetime(c.get("pubDate") or "")
                except (ValueError, TypeError): continue
                at = at if at.tzinfo else at.replace(tzinfo=D.timezone.utc)
                if time.time() - at.timestamp() < 9 * 864e2 and c.get("link", "").startswith("http"): keep.append({"k": k, "t": tidy(c["title"])[:180], "u": c["link"], "s": s, "at": ms(at), "own": 1})
        except Exception as e: print("  no", s, repr(e)[:100])
    if len(keep) < 20: raise ValueError("too few")
    print("  read", got, "files", n); return {"l": sorted(keep, key=lambda x: -x["at"]), "w": w, "seen": ms(now - D.timedelta(minutes=15))}
os.makedirs(OUT, exist_ok=True)
for n, f in ({"slow": [("yields", yields), ("economy", economy), ("holders", holders), ("ships", ships), ("firms", firms), ("fed", fed), ("lands", lands), ("rent", rent), ("fear", fear), ("inflation", inflation), ("history", history)], "news": [("news", news)]}.get(WHAT) or [(WHAT, globals()[WHAT])]): part(n, f)
print("failed:", FAILED); sys.exit(1 if FAILED and len(FAILED) == (11 if WHAT == "slow" else 1) else 0)
