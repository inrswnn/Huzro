"""Mirror the live huzro.com Pages output so a Direct Upload can replace only the homepage.

Crawls huzro.com from the sitemaps and the language prefixes, follows every same-site link and asset
(HTML href/src/srcset, CSS url(), JS and JSON string paths) and writes the files under OUT.
"""
import os, re, sys, urllib.parse, urllib.request, collections, ssl
BASE = "https://huzro.com"
OUT = sys.argv[1]
ctx = ssl.create_default_context(cafile=os.path.expanduser("~/.ccr/ca-bundle.crt")) if os.path.exists(os.path.expanduser("~/.ccr/ca-bundle.crt")) else None
seen, missing = set(), []
q = collections.deque(["/", "/robots.txt", "/sitemap.xml", "/llms.txt", "/404.html", "/favicon.svg", "/favicon.ico",
                       "/apple-touch-icon.png", "/og.png", "/manifest.webmanifest", "/site.webmanifest", "/token.json",
                       "/allocations.json", "/mint/", "/app/", "/blog/feed.xml", "/id/", "/ko/", "/zh/", "/hi/", "/.well-known/security.txt"])
for l in ("id", "ko", "zh", "hi"):
    q.append(f"/{l}/sitemap.xml"); q.append(f"/{l}/blog/feed.xml")
REF = re.compile(r'''(?:href|src|data-src|poster)\s*=\s*["']([^"'#?]+)''', re.I)
# content="..." is a path only for meta tags that name a file (og:image and the like): absolute or rooted values only
CONTENT = re.compile(r'''content\s*=\s*["']((?:https?://|/)[^"'#?\s]+)''', re.I)
SRCSET = re.compile(r'srcset\s*=\s*["\']([^"\']+)', re.I)
CSSURL = re.compile(r'url\(\s*["\']?([^"\')#?]+)', re.I)
STR = re.compile(r'''["'`](/[A-Za-z0-9_\-./]+\.(?:json|js|css|png|jpg|jpeg|webp|svg|woff2|woff|glb|gltf|bin|txt|xml|ico|mp4|webm|html|pdf|wasm))''')
LOC = re.compile(r"<loc>([^<]+)</loc>")
HOSTS = {"huzro.com": "", "www.huzro.com": "", "id.huzro.com": "/id", "ko.huzro.com": "/ko", "zh.huzro.com": "/zh", "hi.huzro.com": "/hi"}

def norm(ref, cur):
    if ref.startswith(("mailto:", "tel:", "javascript:", "data:")): return None
    if " " in ref.strip() or len(ref) > 300: return None  # a content="..." sentence, not a path
    u = urllib.parse.urljoin(BASE + cur, ref.strip())
    p = urllib.parse.urlparse(u)
    if p.netloc not in HOSTS: return None
    path = HOSTS[p.netloc] + (p.path or "/")
    return urllib.parse.unquote(path)

def fetch(path):
    req = urllib.request.Request(BASE + urllib.parse.quote(path), headers={"User-Agent": "Mozilla/5.0 huzro-mirror"})
    try:
        with urllib.request.urlopen(req, timeout=30, context=ctx) as r:
            return r.status, r.headers.get("content-type", ""), r.read()
    except urllib.error.HTTPError as e:
        return e.code, "", b""
    except Exception as e:
        return 0, str(e), b""

while q:
    path = q.popleft()
    if path in seen: continue
    seen.add(path)
    st, ct, body = fetch(path)
    if st != 200:
        missing.append((st, path)); continue
    # a path that serves an HTML page from a directory URL is stored as index.html
    fp = path + "index.html" if path.endswith("/") else path
    dest = os.path.join(OUT, fp.lstrip("/"))
    os.makedirs(os.path.dirname(dest), exist_ok=True)
    open(dest, "wb").write(body)
    if not any(t in ct for t in ("html", "css", "javascript", "json", "xml", "text/plain")): continue
    text = body.decode("utf-8", "replace")
    refs = REF.findall(text) + CONTENT.findall(text) + CSSURL.findall(text) + STR.findall(text) + LOC.findall(text)
    for s in SRCSET.findall(text): refs += [x.strip().split(" ")[0] for x in s.split(",")]
    for r in refs:
        n = norm(r, path)
        if n and n not in seen: q.append(n)
print("files", len(seen) - len(missing))
for st, p in missing: print("miss", st, p)
