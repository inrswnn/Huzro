# huzro.com homepage

One template, five languages: English at huzro.com, and Indonesian, Korean, Chinese and Hindi at
id/ko/zh/hi.huzro.com (served from /id/, /ko/, /zh/, /hi/ on the same Cloudflare Pages project).

- `strings_*.py` hold every visible word; `build.py` checks that each language has the same keys.
- `page.html.j2` is the page; `site.js` (inlined) draws the continuity thread, the pointer-following body,
  the tabs, the live Digital World roster and the waitlist form.
- The waitlist posts JSON to `https://api.huzro.com/api/public/waitlist` (server 1.4.0, `server/waitlist.go`).
  The owner gets each sign-up on Telegram; `/waitlist` lists them and `/sent ID` marks the app as sent.

## Privacy policy

`privacy.html` is the privacy policy for the Huzro app and this site, served at https://huzro.com/privacy/. Google sign-in in the
app (OAuth consent screen, Branding page) links to it, so keep it in step with what the app does with Google data.

## Build

    pip install jinja2
    python3 build.py                      # writes dist/
    API=http://127.0.0.1:8787 python3 build.py   # point the page at a local server

`sitemap.live.xml` is the live sitemap; the build only bumps the homepage `lastmod`.

## Deploy (Cloudflare Pages, Direct Upload)

A Direct Upload replaces the whole site, so the upload must contain every page, not only the homepage:

    python3 tools/mirror.py /tmp/live     # copy the live site
    python3 tools/clean.py /tmp/live      # undo Cloudflare's edge injections (email obfuscation, beacon)
    python3 tools/restyle.py /tmp/live    # other pages: new colours, header, waitlist call to action
    # copy dist/index.html, dist/{id,ko,zh,hi}/index.html, dist/privacy/index.html, dist/sitemap.xml, dist/llms.txt and og.png over it,
    # add _headers, zip the folder and upload it as a new deployment

If anything looks wrong after a deploy, Pages keeps every earlier deployment: Deployments → ⋯ → Rollback.
