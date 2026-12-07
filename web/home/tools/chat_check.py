import asyncio, os, mimetypes
from playwright.async_api import async_playwright
ROOT="/tmp/prev5"
async def run(b, vp, mob, lang, tag):
    ctx=await b.new_context(viewport=vp, is_mobile=mob); pg=await ctx.new_page(); errs=[]
    pg.on("pageerror", lambda e: errs.append(str(e)))
    async def site(route):
        path=route.request.url.split("8103",1)[1].split("?")[0]; f=os.path.join(ROOT,path.lstrip("/"))
        if f.endswith("/") or os.path.isdir(f): f=os.path.join(f,"index.html")
        if not os.path.exists(f): return await route.fulfill(status=404, body="")
        await route.fulfill(status=200, content_type=mimetypes.guess_type(f)[0] or "text/html", body=open(f,"rb").read())
    await pg.route("http://127.0.0.1:8103/**", site)
    async def api(route):
        import urllib.request, urllib.error
        rq=route.request
        req=urllib.request.Request("http://127.0.0.1:8795"+rq.url.split("api.huzro.test",1)[1], data=rq.post_data_buffer if rq.method=="POST" else None,
            headers={"content-type":"application/json","origin":"http://127.0.0.1:8103"}, method=rq.method)
        try:
            r=await asyncio.to_thread(urllib.request.urlopen, req, None, 60); code, body = r.status, r.read()
        except urllib.error.HTTPError as e: code, body = e.code, e.read()
        await route.fulfill(status=code, content_type="application/json", headers={"access-control-allow-origin":"*"}, body=body)
    await pg.route("http://api.huzro.test/**", api)
    await pg.goto("http://127.0.0.1:8103/"+lang, wait_until="networkidle"); await pg.wait_for_timeout(1500)
    await pg.locator("#world").scroll_into_view_if_needed()
    await pg.locator('#roster button.talk[data-name="Bima"]').click()
    await pg.fill("#chat-in", "Bima, ceritain dong obrolan kamu sama Aru tadi" if lang else "Bima, what did you and Aru talk about?")
    await pg.locator("#chat-go").click()
    await pg.wait_for_selector("#chat-log li.them:not(.typing)", timeout=40000)
    await pg.wait_for_timeout(300)
    log=await pg.evaluate("()=>[...document.querySelectorAll('#chat-log li')].map(l=>l.className+': '+l.textContent).concat([document.getElementById('chat-left').textContent, document.querySelectorAll('#events .dlg').length+' feed dialogues'])")
    await pg.screenshot(path=f"/tmp/chat-{tag}.png")
    await pg.keyboard.press("Escape"); await pg.wait_for_timeout(200)
    focus=await pg.evaluate("()=>document.activeElement && document.activeElement.className")
    print(tag, errs, log, "focus back:", focus)
    await ctx.close()
async def main():
    async with async_playwright() as p:
        b=await p.chromium.launch()
        await run(b,{"width":1280,"height":860},False,"","desk-en")
        await run(b,{"width":390,"height":844},True,"id/","mob-id")
        await b.close()
asyncio.run(main())
