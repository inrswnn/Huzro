import asyncio, json, sys
from playwright.async_api import async_playwright
BASE = "http://127.0.0.1:8099"
async def main():
    async with async_playwright() as p:
        b = await p.chromium.launch()
        out = {}
        for name, vp, mob in [("desk", {"width": 1440, "height": 900}, False), ("mob", {"width": 390, "height": 844}, True)]:
            for lang in ["", "id/", "ko/", "zh/", "hi/"]:
                ctx = await b.new_context(viewport=vp, is_mobile=mob, device_scale_factor=1)
                pg = await ctx.new_page(); errs = []
                pg.on("console", lambda m, e=errs: e.append(m.text) if m.type == "error" else None)
                pg.on("pageerror", lambda x, e=errs: e.append(str(x)))
                await pg.goto(BASE + "/" + lang, wait_until="networkidle")
                await pg.wait_for_timeout(1200)
                tag = name + "-" + (lang.strip("/") or "en")
                if lang in ("", "hi/") or name == "desk":
                    await pg.screenshot(path=f"/tmp/shot-{tag}-top.png")
                over = await pg.evaluate("() => document.documentElement.scrollWidth - innerWidth")
                roster = await pg.evaluate("() => [...document.querySelectorAll('#roster b')].map(x=>x.textContent).join(',')")
                out[tag] = {"errors": errs, "hscroll": over, "roster": roster}
                if lang == "" :
                    await pg.locator("#embodiment").scroll_into_view_if_needed(); await pg.wait_for_timeout(300)
                    st = await pg.locator("#stage").bounding_box()
                    await pg.mouse.move(st["x"] + st["width"]*0.85, st["y"] + 60); await pg.wait_for_timeout(900)
                    await pg.locator("#stage").screenshot(path=f"/tmp/shot-{tag}-body-right.png")
                    await pg.mouse.move(st["x"] + st["width"]*0.35, st["y"] + st["height"]*0.7); await pg.wait_for_timeout(900)
                    await pg.locator("#stage").screenshot(path=f"/tmp/shot-{tag}-body-left.png")
                    # tabs
                    await pg.locator("#ft2").click(); vis = await pg.locator("#fp2").is_visible()
                    await pg.locator("#st3").click(); vis2 = await pg.locator("#sp3").is_visible()
                    out[tag]["tabs"] = [vis, vis2]
                    # waitlist end to end
                    await pg.locator("#get").scroll_into_view_if_needed()
                    await pg.locator("#wl-go").click(); await pg.wait_for_timeout(200)
                    out[tag]["empty_err"] = await pg.locator("#wl-err").text_content()
                    await pg.fill("#wl-name", "Tester " + name)
                    await pg.fill("#wl-contact", "tester-" + name + "@example.com")
                    await pg.locator("label:has(input[value=macos])").click()
                    out[tag]["later"] = await pg.locator("#wl-later").text_content()
                    await pg.fill("#wl-country", "Indonesia"); await pg.fill("#wl-why", "I want to help people after a stroke.")
                    await pg.locator("label.check").click()
                    await pg.locator("label:has(input[value=research])").click(); await pg.locator("label:has(input[value=law])").click()
                    await pg.select_option("#wl-src", index=3)
                    await pg.locator("#get .panel").screenshot(path=f"/tmp/shot-{tag}-form.png")
                    await pg.locator("#wl-go").click(); await pg.wait_for_timeout(800)
                    out[tag]["ok"] = await pg.locator("#wl-okline").text_content()
                    await pg.locator("#get .panel").screenshot(path=f"/tmp/shot-{tag}-ok.png")
                    await pg.locator("#wl-again").click()
                    await pg.fill("#wl-name", "Again"); await pg.fill("#wl-contact", "tester-" + name + "@example.com")
                    await pg.locator("#wl-go").click(); await pg.wait_for_timeout(800)
                    out[tag]["dup"] = await pg.locator("#wl-okline").text_content()
                    await pg.screenshot(path=f"/tmp/shot-{tag}-full.png", full_page=True)
                await ctx.close()
        await b.close()
        print(json.dumps(out, ensure_ascii=False, indent=1))
asyncio.run(main())
