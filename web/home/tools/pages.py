"""Screenshot restyled pages from a package folder (served through Playwright routes, no server process)."""
import asyncio, os, sys, mimetypes
from playwright.async_api import async_playwright

ROOT = sys.argv[1]
PAGES = ["/blog/", "/blog/vision-and-mission/", "/token/", "/links/", "/glossary/", "/team/", "/litepaper/", "/app/", "/mint/",
         "/id/blog/who-we-are/", "/ko/blog/", "/hi/glossary/", "/404.html", "/"]


async def main():
    async with async_playwright() as p:
        b = await p.chromium.launch()
        for mob in (False, True):
            for u in PAGES:
                ctx = await b.new_context(viewport={"width": 390, "height": 844} if mob else {"width": 1280, "height": 860}, is_mobile=mob)
                pg = await ctx.new_page()
                errs = []
                pg.on("pageerror", lambda e: errs.append(str(e)[:100]))

                async def site(route):
                    path = route.request.url.split("8102", 1)[1].split("?")[0]
                    f = os.path.join(ROOT, path.lstrip("/"))
                    if f.endswith("/") or os.path.isdir(f):
                        f = os.path.join(f, "index.html")
                    if not os.path.exists(f):
                        return await route.fulfill(status=404, body="")
                    ct = mimetypes.guess_type(f)[0] or "application/octet-stream"
                    await route.fulfill(status=200, content_type=ct, body=open(f, "rb").read())

                await pg.route("http://127.0.0.1:8102/**", site)
                await pg.goto("http://127.0.0.1:8102" + u, wait_until="load")
                await pg.wait_for_timeout(900)
                info = await pg.evaluate("""()=>({bg:getComputedStyle(document.body).backgroundColor,
                  cta:(document.querySelector('header .cta')||{}).textContent, over:document.documentElement.scrollWidth-innerWidth})""")
                tag = ("m" if mob else "d") + u.strip("/").replace("/", "_").replace(".html", "")
                if not mob or u in ("/blog/vision-and-mission/", "/token/", "/id/blog/who-we-are/"):
                    await pg.screenshot(path=f"/tmp/new-{tag or 'home'}.png")
                print(("mob " if mob else "desk"), u, info, errs[:2])
                await ctx.close()
        await b.close()

asyncio.run(main())
