"""Bring every page of the mirrored site in line with the new homepage.

- styles.css and tool.css: the new near-black page colour, card colour, pill buttons, outlined header CTA
- every <header class="nav">: the homepage's navigation in the page's language and "Join the waitlist"
- old homepage anchors (/#foundations) still work because the new homepage keeps those ids
- cache-busters bumped so browsers fetch the new stylesheet

python3 tools/restyle.py <site-folder>
"""
import os, re, sys

sys.path.insert(0, os.path.dirname(os.path.dirname(os.path.abspath(__file__))))
from strings_en import EN
from strings_id import ID
from strings_ko import KO
from strings_zh import ZH
from strings_hi import HI

ROOT = sys.argv[1]
VER = "20261207"
LANG = {"": EN, "id": ID, "ko": KO, "zh": ZH, "hi": HI}
MARK = ('<svg width="26" height="26" viewBox="0 0 200 200" aria-hidden="true"><g fill="none" stroke="#ECECE9" stroke-width="14" '
        'stroke-linecap="round" stroke-linejoin="round"><path d="M48 34V166M152 34V166"/><path d="M48 100C72 64 88 64 100 100S128 136 152 100"/>'
        '<path d="M48 100C72 136 88 136 100 100S128 64 152 100" stroke="#FFAE2B"/></g></svg>')


def header(t, rel):
    """rel is the page path inside its language, e.g. blog/x/index.html."""
    n = t["nav"]
    items = [("/#vision", n[0]), ("/#embodiment", n[1]), ("https://huzro.com/world/", n[2]), ("/#products", n[3]),
             ("/#existence", n[4]), ("/#roadmap", n[5]), ("/blog/", n[6]), ("https://huzro.com/token/", "$HUZRO")]
    cur = "/blog/" if rel.startswith("blog/") else "https://huzro.com/token/" if rel.startswith("token/") else None
    links = "".join(f'<a href="{h}"' + (' aria-current="page"' if h == cur else "") + f">{l}</a>" for h, l in items)
    return (f'<header class="nav"><div class="wrap">\n  <a class="brand" href="/" aria-label="Huzro">{MARK}Huzro</a>\n'
            f'  <nav class="links" aria-label="Main">{links}</nav>\n'
            f'  <a class="pill cta" href="/#get">{t["cta_join"]}</a>\n</div></header>')


CSS_STYLES = [
    ("--char-0:#1C1C1B;", "--char-0:#0E0E0D;"),
    ("--char-1:#242423;", "--char-1:#171716;"),
    ("--char-2:#2E2E2C;", "--char-2:#232322;"),
    ("--ember-ink:#1C1C1B;", "--ember-ink:#0E0E0D;"),
    ("background:rgba(28,28,27,.86)", "background:rgba(14,14,13,.86)"),
    ("border-radius:6px;padding:12px 20px", "border-radius:999px;padding:12px 22px;min-height:44px"),
]
CSS_TAIL = """
/* 2026-12-07: aligned with the new homepage */
.nav .wrap{height:auto;padding-top:14px;padding-bottom:14px}
.links{gap:22px}.links a{font-size:14px;font-weight:500}.links a[aria-current=page]{color:var(--silver-0)}
.nav .cta{background:none;border:1px solid var(--ember);color:var(--ember);font-size:14px;padding:0 18px}
.nav .cta:hover{background:var(--ember-soft);color:var(--ember)}
.brand svg{width:26px;height:26px}
@media(max-width:900px){.links{display:none}.nav .cta{margin-left:auto}}
"""
CSS_TOOL = [
    ("--char-0:#1C1C1B;--char-1:#242423;--char-2:#2E2E2C;", "--char-0:#0E0E0D;--char-1:#171716;--char-2:#232322;"),
    ("button{appearance:none;border:1px solid transparent;border-radius:6px;", "button{appearance:none;border:1px solid transparent;border-radius:999px;"),
]


def patch(path, pairs, tail=""):
    s = open(path, encoding="utf-8").read()
    for a, b in pairs:
        if a not in s and b in s:  # already restyled by an earlier deploy
            continue
        if a not in s:
            raise SystemExit(f"{path}: expected text not found: {a}")
        s = s.replace(a, b)
    if tail and "aligned with the new homepage" not in s:
        s += tail
    open(path, "w", encoding="utf-8").write(s)


patch(os.path.join(ROOT, "styles.css"), CSS_STYLES, CSS_TAIL)
patch(os.path.join(ROOT, "tool.css"), CSS_TOOL)

changed = 0
HDR = re.compile(r'<header class="nav">.*?</header>', re.S)
for d, _, fs in os.walk(ROOT):
    for f in fs:
        if not f.endswith(".html"):
            continue
        p = os.path.join(d, f)
        rel = os.path.relpath(p, ROOT).replace(os.sep, "/")
        first = rel.split("/")[0]
        lang = first if first in LANG and first else ""
        rel_in = rel[len(lang) + 1:] if lang else rel
        s = open(p, encoding="utf-8").read()
        o = s
        if rel_in == "index.html":  # the homepages are built separately
            continue
        s = HDR.sub(lambda m: header(LANG[lang], rel_in), s, count=1)
        # the call to action at the end of each article: the app is free, so it asks people to join the waitlist
        s = re.sub(r'(<a class="pill dark" href="/#get">)[^<]+(</a>)', lambda m: m.group(1) + LANG[lang]["cta_free"] + m.group(2), s)
        s = re.sub(r"(styles|tool)\.css\?v=[0-9a-z]+", rf"\1.css?v={VER}", s)
        s = s.replace('<meta name="theme-color" content="#1C1C1B">', '<meta name="theme-color" content="#0E0E0D">')
        if s != o:
            open(p, "w", encoding="utf-8").write(s)
            changed += 1
print("pages changed:", changed)

# "Who we are": Huzro Legacy is free and Huzro for business is paid. The live page may still hold the original
# sentence about buying, or the earlier "Huzro is free" sentence; either one is replaced.
WHO = {
    "blog/who-we-are/index.html": (["That is also where you can buy Huzro and Huzro Legacy.",
                                    'Huzro is free: <a href="/#get">join the waitlist</a> and we send you the app.',
                                   'Huzro Legacy is free: <a href="/#get">join the waitlist</a> and we send you the app. Huzro for business is paid: <a href="/business/">apply for the pilot</a>.'],
                                   'Huzro Legacy is free: <a href="/#get">join the waitlist</a> and we send you the app. Huzro for business is paid: <a href="/business/">see Huzro for business</a>.'),
    "id/blog/who-we-are/index.html": (["Di sana juga kamu bisa membeli Huzro dan Huzro Legacy.",
                                       'Huzro gratis: <a href="/#get">gabung waitlist</a> dan kami kirim aplikasinya ke kamu.',
                                   'Huzro Legacy gratis: <a href="/#get">gabung waitlist</a> dan kami kirim aplikasinya ke kamu. Huzro untuk bisnis berbayar: <a href="/bisnis/">daftar pilot</a>.'],
                                      'Huzro Legacy gratis: <a href="/#get">gabung waitlist</a> dan kami kirim aplikasinya ke kamu. Huzro untuk bisnis berbayar: <a href="/bisnis/">lihat Huzro untuk bisnis</a>.'),
    "ko/blog/who-we-are/index.html": (["거기서 Huzro와 Huzro Legacy를 구매할 수도 있습니다.",
                                       'Huzro는 무료입니다. <a href="/#get">대기자 명단에 등록</a>하시면 앱을 보내 드립니다.',
                                   'Huzro Legacy는 무료입니다. <a href="/#get">대기자 명단에 등록</a>하시면 앱을 보내 드립니다. 비즈니스용 Huzro는 유료이며 <a href="https://huzro.com/business/">시범 운영에 신청</a>할 수 있습니다.'],
                                      'Huzro Legacy는 무료입니다. <a href="/#get">대기자 명단에 등록</a>하시면 앱을 보내 드립니다. 비즈니스용 Huzro는 유료이며 <a href="https://huzro.com/business/">비즈니스용 Huzro 페이지</a>에서 확인하세요.'),
    "zh/blog/who-we-are/index.html": (["，你也可以在那里购买 Huzro 和 Huzro Legacy。",
                                       '。Huzro 免费：<a href="/#get">加入等候名单</a>，我们会把应用发给你。',
                                   '。Huzro Legacy 免费：<a href="/#get">加入等候名单</a>，我们会把应用发给你。企业版 Huzro 需要付费，可<a href="https://huzro.com/business/">申请试点</a>。'],
                                      '。Huzro Legacy 免费：<a href="/#get">加入等候名单</a>，我们会把应用发给你。企业版 Huzro 需要付费，可<a href="https://huzro.com/business/">查看企业版 Huzro</a>。'),
    "hi/blog/who-we-are/index.html": (["वहीं आप Huzro और Huzro Legacy ख़रीद भी सकते हैं।",
                                       'Huzro मुफ़्त है: <a href="/#get">वेटलिस्ट से जुड़ें</a> और हम आपको ऐप भेजेंगे।',
                                   'Huzro Legacy मुफ़्त है: <a href="/#get">वेटलिस्ट से जुड़ें</a> और हम आपको ऐप भेजेंगे। व्यवसाय के लिए Huzro सशुल्क है: <a href="https://huzro.com/business/">पायलट के लिए आवेदन करें</a>।'],
                                      'Huzro Legacy मुफ़्त है: <a href="/#get">वेटलिस्ट से जुड़ें</a> और हम आपको ऐप भेजेंगे। व्यवसाय के लिए Huzro सशुल्क है: <a href="https://huzro.com/business/">व्यवसाय के लिए Huzro देखें</a>।'),
}
for rel, (olds, b) in WHO.items():
    p = os.path.join(ROOT, rel)
    s = open(p, encoding="utf-8").read()
    if b in s:
        continue
    hit = [a for a in olds if a in s]
    if not hit:
        raise SystemExit(f"{rel}: sentence not found")
    open(p, "w", encoding="utf-8").write(s.replace(hit[0], b))
print("who-we-are pages checked:", len(WHO))
