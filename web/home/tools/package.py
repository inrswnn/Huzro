"""Turn a mirrored copy of the live huzro.com (tools/mirror.py + tools/clean.py) into the next Direct Upload.

Adds only the privacy policy: privacy/index.html, a "Privacy policy" link in each homepage footer
(huzro.com and id/ko/zh/hi) and a sitemap entry. Every other live file is left byte for byte.
Prints a report: how the live homepage differs from what build.py makes from this branch.

python3 tools/package.py SITE_DIR DIST_DIR
"""
import difflib, os, re, shutil, sys

SITE, DIST = sys.argv[1], sys.argv[2]
HERE = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
LABEL = {"": "Privacy policy", "id": "Kebijakan privasi", "ko": "개인정보처리방침", "zh": "隐私政策", "hi": "गोपनीयता नीति"}
LINK = '<a href="https://huzro.com/privacy/">{}</a>'
problems = []

os.makedirs(os.path.join(SITE, "privacy"), exist_ok=True)
shutil.copy(os.path.join(HERE, "privacy.html"), os.path.join(SITE, "privacy", "index.html"))

for folder, label in LABEL.items():
    p = os.path.join(SITE, folder, "index.html")
    if not os.path.exists(p):
        problems.append(f"missing live homepage {folder or '/'}"); continue
    s = open(p, encoding="utf-8").read()
    if "huzro.com/privacy/" in s:
        print("footer already links privacy:", folder or "/"); continue
    # the footer's "explore" column ends with the Links page
    m = re.search(r'(<footer.*?<a href="https://huzro\.com/links/">[^<]*</a>)', s, re.S)
    if not m:
        problems.append(f"footer links/ anchor not found in {folder or '/'}"); continue
    s = s[:m.end()] + LINK.format(label) + s[m.end():]
    open(p, "w", encoding="utf-8").write(s)
    print("footer link added:", folder or "/")

    # report: live page vs this branch's build, ignoring the link just added
    b = os.path.join(DIST, folder, "index.html")
    if os.path.exists(b):
        live = re.sub(r">\s+<", "><", s).split("><")
        built = re.sub(r">\s+<", "><", open(b, encoding="utf-8").read()).split("><")
        d = [l for l in difflib.unified_diff(built, live, "branch-build", "live", n=0, lineterm="") if l[:1] in "+-" and l[:3] not in ("+++", "---")]
        print(f"  live vs branch build ({folder or '/'}): {len(d)} differing fragments")
        for l in d[:12]:
            print("   ", l[:160])

sm = os.path.join(SITE, "sitemap.xml")
if os.path.exists(sm):
    s = open(sm, encoding="utf-8").read()
    if "https://huzro.com/privacy/" not in s:
        s = s.replace("</urlset>", "<url><loc>https://huzro.com/privacy/</loc></url></urlset>", 1)
        open(sm, "w", encoding="utf-8").write(s)
else:
    problems.append("missing live sitemap.xml")

files = sum(len(fs) for _, _, fs in os.walk(SITE))
size = sum(os.path.getsize(os.path.join(d, f)) for d, _, fs in os.walk(SITE) for f in fs)
print(f"package: {files} files, {size / 1e6:.1f} MB")
if problems:
    print("PROBLEMS:", *problems, sep="\n  ")
    sys.exit(1)
