"""Check the live feed with a mocked API (no server process): first load, then a poll that brings new moves."""
import asyncio, json, os, time
from playwright.async_api import async_playwright

ROOT = "dist"
API = "http://127.0.0.1:8791"
now = time.time()
LOCS = [{"id": 1, "name": "The Harbor"}, {"id": 2, "name": "The Garden"}, {"id": 3, "name": "The School"}, {"id": 4, "name": "The Studio"}]
RES = [{"id": i, "name": n, "profession": p, "state": "active", "location_id": 1 + i % 4}
       for i, (n, p) in enumerate([("Aru", "Archivist"), ("Bima", "Builder"), ("Citra", "Musician")], start=2)]
calls = {"n": 0}


def world():
    return {"day": 22, "locations": LOCS, "residents": RES, "events": []}


def live(after):
    calls["n"] += 1
    if after == 0:
        evs = [{"id": 10, "at": now - 900, "kind": "entity_interacted", "entity_id": 2, "other_id": 3, "location_id": 2, "text": "Aru and Bima talked about the harvest at The Garden."},
               {"id": 11, "at": now - 600, "kind": "moved", "entity_id": 4, "other_id": 1, "location_id": 3, "text": "Citra went to The School."}]
    elif after == 11:
        evs = [{"id": 12, "at": now - 5, "kind": "moved", "entity_id": 2, "other_id": 3, "location_id": 4, "text": "Aru went to The Studio."}]
    else:
        evs = []
    return {"tick": 99, "events": evs, "residents": RES, "last_tick_at": now - 5}


async def main():
    async with async_playwright() as p:
        b = await p.chromium.launch()
        for lang in ["", "id/"]:
            ctx = await b.new_context(viewport={"width": 1440, "height": 900})
            await ctx.add_init_script("window.__fast=1")
            pg = await ctx.new_page()
            errs = []
            pg.on("pageerror", lambda e: errs.append(str(e)))

            async def api(route):
                u = route.request.url
                if "/world/live" in u:
                    after = int(u.split("after=")[1])
                    body = live(after)
                elif "/api/public/world" in u:
                    body = world()
                else:
                    return await route.fulfill(status=404, body="")
                await route.fulfill(status=200, content_type="application/json", headers={"access-control-allow-origin": "*"}, body=json.dumps(body))

            async def site(route):
                path = route.request.url.split("8101", 1)[1].split("?")[0]
                f = os.path.join(ROOT, path.lstrip("/"))
                if f.endswith("/") or os.path.isdir(f):
                    f = os.path.join(f, "index.html")
                if not os.path.exists(f):
                    return await route.fulfill(status=404, body="")
                ct = "text/html" if f.endswith(".html") else "font/woff2" if f.endswith(".woff2") else "application/octet-stream"
                await route.fulfill(status=200, content_type=ct, body=open(f, "rb").read())

            await pg.route(API + "/**", api)
            await pg.route("http://127.0.0.1:8101/**", site)
            await pg.clock.install()
            await pg.goto("http://127.0.0.1:8101/" + lang, wait_until="networkidle")
            await pg.clock.run_for(2000)
            first = await pg.evaluate("()=>[...document.querySelectorAll('#events li')].map(l=>l.innerText.replace(/\\n/g,' | '))")
            await pg.clock.run_for(21000)
            await pg.wait_for_timeout(300)
            after = await pg.evaluate("()=>[...document.querySelectorAll('#events li')].map(l=>l.innerText.replace(/\\n/g,' | '))")
            newc = await pg.evaluate("()=>document.querySelectorAll('#events li.new').length")
            aru = await pg.evaluate("()=>{const e=document.querySelector('#roster li[data-id=\"2\"] em');return e&&e.textContent}")
            await pg.locator("#world").screenshot(path=f"/tmp/live-{lang.strip('/') or 'en'}.png")
            print(lang or "en", "errors", errs, "polls", calls["n"])
            print("  first", first)
            print("  after", after, "new rows", newc, "| Aru roster:", aru)
            await ctx.close()
        await b.close()

asyncio.run(main())
