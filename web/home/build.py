"""Build the huzro.com homepage in five languages from one template.

python3 build.py            -> writes dist/ (index.html, id/, ko/, zh/, hi/, llms.txt, sitemap.xml)
API=http://127.0.0.1:8080 python3 build.py   -> point the live roster and the waitlist at a local server
"""
import json, os, re, shutil, sys, datetime
from jinja2 import Environment, FileSystemLoader, select_autoescape

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
from strings_en import EN
from strings_id import ID
from strings_ko import KO
from strings_zh import ZH
from strings_hi import HI

HERE = os.path.dirname(os.path.abspath(__file__))
OUT = os.environ.get("OUT", os.path.join(HERE, "dist"))
API = os.environ.get("API", "https://api.huzro.com")
TODAY = datetime.date.today().isoformat()

# (code, folder under huzro.com, served host, name in its own language)
LANGS = [
    ("en", "", "https://huzro.com/", "English", EN),
    ("id", "id", "https://id.huzro.com/", "Indonesia", ID),
    ("ko", "ko", "https://ko.huzro.com/", "한국어", KO),
    ("zh-Hans", "zh", "https://zh.huzro.com/", "中文", ZH),
    ("hi", "hi", "https://hi.huzro.com/", "हिन्दी", HI),
]
PLATFORMS = [("android", "Android"), ("ios", "iOS"), ("macos", "macOS"), ("windows", "Windows"), ("linux", "Linux")]
# shown until the live world answers
RESIDENTS = [("Aru", "Archivist", "the Garden"), ("Bima", "Builder", "the School"), ("Citra", "Musician", "the Commons"),
             ("Dara", "Teacher", "the Market"), ("Elan", "Trader", "the School"), ("Fira", "Gardener", "the Garden"),
             ("Galang", "Engineer", "the Garden"), ("Hana", "Storyteller", "the Studio"), ("Iko", "Cartographer", "the Commons")]
# form checks the client makes before posting
CHECKS = {
    "en": ("Please enter your name.", "Enter an email address or a Telegram username, such as @username."),
    "id": ("Isi nama kamu dulu.", "Isi alamat email atau username Telegram, misalnya @username."),
    "ko": ("이름을 입력해 주세요.", "이메일 주소나 @username 같은 텔레그램 사용자명을 입력해 주세요."),
    "zh-Hans": ("请输入你的名字。", "请输入邮箱地址或 Telegram 用户名，例如 @username。"),
    "hi": ("कृपया अपना नाम लिखें।", "ईमेल पता या Telegram यूज़रनेम लिखें, जैसे @username।"),
}
FONT_EXTRA = {
    "en": "", "id": "",
    "ko": '"Apple SD Gothic Neo","Noto Sans KR","Malgun Gothic",',
    "zh-Hans": '"PingFang SC","Noto Sans SC","Microsoft YaHei",',
    "hi": '"Noto Sans Devanagari","Nirmala UI","Kohinoor Devanagari",',
}
SERIF_EXTRA = {"en": "", "id": "", "ko": '"Noto Serif KR",', "zh-Hans": '"Noto Serif SC","Songti SC",', "hi": '"Noto Serif Devanagari",'}

REQUIRED = set(EN)


def check_keys():
    for code, _, _, _, t in LANGS:
        missing, extra = REQUIRED - set(t), set(t) - REQUIRED
        if missing or extra:
            raise SystemExit(f"{code}: missing {sorted(missing)} extra {sorted(extra)}")
        for k, v in EN.items():
            if isinstance(v, list) and len(t[k]) != len(v):
                raise SystemExit(f"{code}: {k} has {len(t[k])} items, English has {len(v)}")


def jsonld(t, code):
    graph = [
        {"@type": "WebSite", "@id": "https://huzro.com/#website", "url": t["host"], "name": "Huzro", "inLanguage": code,
         "publisher": {"@id": "https://huzro.com/#org"}},
        {"@type": "Organization", "@id": "https://huzro.com/#org", "name": "Huzro", "url": "https://huzro.com/",
         "logo": "https://huzro.com/apple-touch-icon.png", "email": "hello@huzro.com",
         "contactPoint": [{"@type": "ContactPoint", "contactType": "customer support", "email": "support@huzro.com"}],
         "founder": {"@type": "Person", "name": "Risky Kurniawan", "url": "https://huzro.com/team/"},
         "sameAs": ["https://x.com/Huzroofficial", "https://t.me/HuzroUpdates", "https://t.me/HuzraCommunity", "https://instagram.com/huzroofficial",
                    "https://github.com/inrswnn/Huzro"]},
        {"@type": "WebPage", "@id": t["host"] + "#page", "url": t["host"], "name": t["title"], "description": t["desc"],
         "inLanguage": code, "isPartOf": {"@id": "https://huzro.com/#website"}, "about": {"@id": "https://huzro.com/#app"},
         "primaryImageOfPage": "https://huzro.com/og.png"},
        {"@type": "SoftwareApplication", "@id": "https://huzro.com/#app", "name": "Huzro Legacy",
         "applicationCategory": "UtilitiesApplication", "operatingSystem": "Android",
         "description": EN["apps"][1][2], "url": "https://huzro.com/", "license": "https://www.gnu.org/licenses/agpl-3.0.html",
         "isAccessibleForFree": True, "offers": {"@type": "Offer", "price": "0", "priceCurrency": "USD"},
         "publisher": {"@id": "https://huzro.com/#org"}},
        # Huzro for business is paid and in pilot: no price is published yet, so no Offer
        {"@type": "SoftwareApplication", "@id": "https://huzro.com/business/#app", "name": "Huzro",
         "applicationCategory": "BusinessApplication", "operatingSystem": "Android",
         "description": EN["apps"][0][2], "url": "https://huzro.com/business/", "isAccessibleForFree": False,
         "publisher": {"@id": "https://huzro.com/#org"}},
        {"@type": "SoftwareSourceCode", "name": "Huzro engine and Huzro Legacy", "codeRepository": "https://github.com/inrswnn/Huzro",
         "programmingLanguage": ["Go", "Kotlin"], "license": "https://www.gnu.org/licenses/agpl-3.0.html"},
        {"@type": "ScholarlyArticle", "headline": "Artificial Embodiment: Neural-to-Body Interfaces for Human Agency After Severe Neurological Impairment",
         "url": "https://www.alphaxiv.org/abs/2612.huzro-artificial-embodiment", "datePublished": "2026-12-07",
         "author": {"@type": "Person", "name": "Risky Kurniawan"}},
    ]
    # "</" cannot appear inside a script element
    return json.dumps({"@context": "https://schema.org", "@graph": graph}, ensure_ascii=False).replace("</", "<\\/")


def main():
    check_keys()
    env = Environment(loader=FileSystemLoader(HERE), autoescape=select_autoescape(["html", "j2"]), trim_blocks=False)
    env.policies["json.dumps_kwargs"] = {"ensure_ascii": False}
    tpl = env.get_template("page.html.j2")
    js = open(os.path.join(HERE, "site.js"), encoding="utf-8").read()
    langs = [{"code": c, "host": h, "name": n} for c, _, h, n, _ in LANGS]
    if os.path.isdir(OUT):
        shutil.rmtree(OUT)
    os.makedirs(OUT)
    from markupsafe import Markup
    for code, folder, host, _, t in LANGS:
        assert t["host"] == host, code
        need_name, need_contact = CHECKS[code]
        data = {k: t[k] for k in ("now", "w_at", "w_day", "later", "f_sending", "ok_android", "ok_other", "ok_already",
                                  "err_generic", "err_rate", "mv", "chat_btn", "chat_title", "chat_ph", "chat_note", "chat_err", "chat_limit", "chat_rest", "chat_left")}
        data.update(lang=code, api=API, need_name=need_name, need_contact=need_contact,
                    uses=[[u[0], u[2]] for u in t["uses"]], platforms=PLATFORMS)
        html = tpl.render(t=t, langs=langs, residents=RESIDENTS, platforms=PLATFORMS,
                          jsonld=Markup(jsonld(t, code)), js=Markup(js),
                          jsdata=Markup(json.dumps(data, ensure_ascii=False).replace("</", "<\\/")),
                          font_extra=Markup(FONT_EXTRA[code]), serif_extra=Markup(SERIF_EXTRA[code]))
        html = re.sub(r"\n\s*\n", "\n", html)
        d = os.path.join(OUT, folder) if folder else OUT
        os.makedirs(d, exist_ok=True)
        with open(os.path.join(d, "index.html"), "w", encoding="utf-8") as f:
            f.write(html)
        print(f"{code:8} {len(html):>7} bytes  {host}")

    # sitemap: keep the live file, bump the homepage's lastmod and add x-default to its alternates
    sm = open(os.path.join(HERE, "sitemap.live.xml"), encoding="utf-8").read()
    row = re.search(r"<url><loc>https://huzro\.com/</loc>.*?</url>", sm).group(0)
    new = re.sub(r"<lastmod>[^<]*</lastmod>", f"<lastmod>{TODAY}</lastmod>", row)
    if "x-default" not in new:
        new = new.replace("</url>", '<xhtml:link rel="alternate" hreflang="x-default" href="https://huzro.com/"/></url>')
    sm = sm.replace(row, new)
    extra = ""
    for loc, alts in (("https://huzro.com/business/", [("en", "https://huzro.com/business/"), ("id", "https://id.huzro.com/bisnis/")]),
                      ("https://id.huzro.com/bisnis/", [("en", "https://huzro.com/business/"), ("id", "https://id.huzro.com/bisnis/")]),
                      ("https://huzro.com/privacy/", []),
                      *[(d["url"], []) for d in DOCS]):
        if f"<loc>{loc}</loc>" not in sm:
            links = "".join(f'<xhtml:link rel="alternate" hreflang="{h}" href="{u}"/>' for h, u in alts)
            extra += f"  <url><loc>{loc}</loc><lastmod>{TODAY}</lastmod>{links}</url>\n"
    sm = sm.replace("</urlset>", extra + "</urlset>")
    with open(os.path.join(OUT, "sitemap.xml"), "w", encoding="utf-8") as f:
        f.write(sm)
    os.makedirs(os.path.join(OUT, "privacy"), exist_ok=True)
    shutil.copy(os.path.join(HERE, "privacy.html"), os.path.join(OUT, "privacy", "index.html"))
    shutil.copy(os.path.join(HERE, "llms.txt"), os.path.join(OUT, "llms.txt"))
    build_business(env, Markup)
    build_docs(env, Markup)


# The "works with" strip on the business page: our own brands first, then the apps and chain Huzro works with.
# img is a file in logos/ (copied to /business/logos/); logos only, the name goes in alt.
LOGO_ROWS = [  # three rows, no logo in two rows
    [("huzra.svg", "Huzra", 26), ("bca.svg", "BCA", 26), ("shopee.svg", "Shopee", 30), ("telegram.svg", "Telegram", 28),
     ("solana.svg", "Solana", 26), ("instagram.svg", "Instagram", 28), ("blibli.svg", "Blibli", 28)],
    [("kypso.png", "Kypso", 20), ("whatsapp.svg", "WhatsApp Business", 30), ("bri.png", "BRI", 32), ("tokopedia.svg", "Tokopedia", 24),
     ("googlesheets.svg", "Google Sheets", 28), ("tether.svg", "USDT", 28), ("bukalapak.svg", "Bukalapak", 28)],
    [("ocbc.png", "OCBC", 22), ("tiktok.svg", "TikTok Shop", 30), ("bni.svg", "BNI", 26), ("lazada.png", "Lazada", 30),
     ("googledrive.svg", "Google Drive", 28), ("facebook.svg", "Facebook", 28)],
]
LOGOS = [[{"img": a, "alt": b, "h": c} for a, b, c in row] for row in LOGO_ROWS]


def build_business(env, Markup):
    """Huzro for business (paid app, sold directly): huzro.com/business/ and id.huzro.com/bisnis/."""
    from strings_biz import BIZ
    en, idn = BIZ["en"], BIZ["id"]
    if set(en) != set(idn):
        raise SystemExit(f"business: keys differ {sorted(set(en) ^ set(idn))}")
    for k, v in en.items():
        if isinstance(v, list) and len(idn[k]) != len(v):
            raise SystemExit(f"business id: {k} has {len(idn[k])} items, English has {len(v)}")
    tpl = env.get_template("business.html.j2")
    pages = [{"lang": t["lang"], "url": t["url"]} for t in BIZ.values()]
    for t in BIZ.values():
        ld = {"@context": "https://schema.org", "@graph": [
            {"@type": "WebPage", "url": t["url"], "name": t["title"], "description": t["desc"], "inLanguage": t["lang"],
             "about": {"@id": "https://huzro.com/business/#app"}},
            {"@type": "SoftwareApplication", "@id": "https://huzro.com/business/#app", "name": "Huzro",
             "applicationCategory": "BusinessApplication", "operatingSystem": "Android", "url": "https://huzro.com/business/",
             "description": BIZ["en"]["desc"], "isAccessibleForFree": False,
             "offers": {"@type": "Offer", "price": "1500000", "priceCurrency": "IDR", "priceValidUntil": "2027-01-15", "url": t["url"] + "#join"},
             "publisher": {"@type": "Organization", "name": "Huzro", "url": "https://huzro.com/"}}]}
        data = {k: t[k] for k in ("lang", "need_name", "need_email", "need_wa", "need_other", "ok", "ok_already", "err_generic", "err_rate", "f_sending")}
        data["api"] = API
        html = tpl.render(t=t, pages=pages, logos=LOGOS, docs=[d for d in DOCS if d["lang"] == t["lang"]],
                          jsonld=Markup(json.dumps(ld, ensure_ascii=False).replace("</", "<\\/")),
                          jsdata=Markup(json.dumps(data, ensure_ascii=False).replace("</", "<\\/")))
        html = re.sub(r"\n\s*\n", "\n", html)
        d = os.path.join(OUT, t["path"])
        os.makedirs(d, exist_ok=True)
        if t["lang"] == "en":
            shutil.copytree(os.path.join(HERE, "logos"), os.path.join(d, "logos"), dirs_exist_ok=True)
        with open(os.path.join(d, "index.html"), "w", encoding="utf-8") as f:
            f.write(html)
        print(f"business {t['lang']:3} {len(html):>7} bytes  {t['url']}")


# Company profile and business proposal in Indonesian and English: PDFs and page images are made by tools/docs/render.py into docs/.
DOCS = [
    {"slug": "huzro-company-profile", "kind": "profile", "lang": "id", "title": "Company Profile", "path": "id/bisnis/profil/", "url": "https://id.huzro.com/bisnis/profil/",
     "desc": "Siapa Huzro, produk kami, cara kerja Manajer dan karyawan AI, serta keamanan dan privasinya."},
    {"slug": "huzro-proposal-bisnis", "kind": "proposal", "lang": "id", "title": "Proposal Bisnis", "path": "id/bisnis/proposal/", "url": "https://id.huzro.com/bisnis/proposal/",
     "desc": "Masalah yang Huzro selesaikan, untuk siapa, kompetitor, paket dan harga, setup tiga langkah, dan langkah berikutnya."},
    {"slug": "huzro-company-profile-en", "kind": "profile", "lang": "en", "title": "Company Profile", "path": "business/company-profile/", "url": "https://huzro.com/business/company-profile/",
     "desc": "Who Huzro is, our products, how the Manager and AI team members work, and security and privacy."},
    {"slug": "huzro-business-proposal-en", "kind": "proposal", "lang": "en", "title": "Business Proposal", "path": "business/proposal/", "url": "https://huzro.com/business/proposal/",
     "desc": "The problem Huzro solves, who it is for, competitors, plans and pricing, the three-step setup and next steps."},
]
for _d in DOCS:
    _d["base"] = f"https://huzro.com/docs/{_d['slug']}"
    _d["pdf"] = f"https://huzro.com/docs/{_d['slug']}.pdf"
    _dir = os.path.join(HERE, "docs", _d["slug"])  # missing until tools/docs/render.py web has run
    _d["n"] = len([f for f in os.listdir(_dir) if f.endswith(".webp")]) if os.path.isdir(_dir) else 0
    _d["kb"] = os.path.getsize(_dir + ".pdf") // 1024 if os.path.exists(_dir + ".pdf") else 0

DOC_UI = {
    "id": {"biz": "https://id.huzro.com/bisnis/", "biz_name": "Huzro untuk bisnis", "dl": "Unduh PDF", "read": "Baca",
           "meta": "{n} halaman, edisi Desember 2026. PDF {kb} KB.", "pages": "Isi dokumen", "alt": "{title} Huzro, halaman {i} dari {n}",
           "end_h": "Tertarik pakai Huzro?", "end_p": "Isi formulir singkat, tim Huzro akan menghubungi kamu lewat WhatsApp.",
           "cta": "Daftar sekarang", "privacy": "Privasi"},
    "en": {"biz": "https://huzro.com/business/", "biz_name": "Huzro for business", "dl": "Download PDF", "read": "Read",
           "meta": "{n} pages, December 2026 edition. PDF {kb} KB.", "pages": "Document pages", "alt": "Huzro {title}, page {i} of {n}",
           "end_h": "Interested in Huzro?", "end_p": "Fill in a short form and the Huzro team will contact you on WhatsApp.",
           "cta": "Sign up now", "privacy": "Privacy"},
}


def build_docs(env, Markup):
    """Reader pages: each PDF page as an image (embedded PDFs download instead of showing in Chrome on Android)."""
    if any(d["n"] == 0 for d in DOCS):
        raise SystemExit("docs: run tools/docs/render.py and then render.py web first")
    shutil.copytree(os.path.join(HERE, "docs"), os.path.join(OUT, "docs"), dirs_exist_ok=True)
    tpl = env.get_template("doc.html.j2")
    for d in DOCS:
        other = next(o for o in DOCS if o["lang"] == d["lang"] and o is not d)
        alt = next(o for o in DOCS if o["lang"] != d["lang"] and o["kind"] == d["kind"])
        ld = {"@context": "https://schema.org", "@type": "DigitalDocument", "name": f"Huzro {d['title']}", "description": d["desc"],
              "url": d["url"], "inLanguage": d["lang"], "encodingFormat": "application/pdf", "contentUrl": d["pdf"], "numberOfPages": d["n"],
              "publisher": {"@type": "Organization", "name": "Huzro", "url": "https://huzro.com/"}}
        html = tpl.render(d=d, other=other, alt=alt, L=DOC_UI[d["lang"]],
                          jsonld=Markup(json.dumps(ld, ensure_ascii=False).replace("</", "<\\/")))
        out = os.path.join(OUT, d["path"])
        os.makedirs(out, exist_ok=True)
        with open(os.path.join(out, "index.html"), "w", encoding="utf-8") as f:
            f.write(re.sub(r"\n\s*\n", "\n", html))
        print(f"doc {d['slug']:28} {d['n']} pages  {d['url']}")


if __name__ == "__main__":
    main()
