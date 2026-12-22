"""Crawls huzro.com, id.huzro.com, sekar.huzro.com, ai.huzro.com and legacy.huzro.com and reports broken links.
Pages on these hosts are crawled; every link and asset they use is checked. Exits 1 if a link on our own hosts is broken."""
import re, sys, urllib.request, urllib.error
from urllib.parse import urljoin, urldefrag, urlparse
from concurrent.futures import ThreadPoolExecutor

OWN = {"huzro.com", "id.huzro.com", "sekar.huzro.com", "ai.huzro.com", "legacy.huzro.com"}
START = [f"https://{h}/" for h in sorted(OWN)]
UA = {"User-Agent": "Mozilla/5.0 (huzro link check)"}
MAX_PAGES = 600
status, pages, refs = {}, [], {}


def fetch(url):
    try:
        r = urllib.request.urlopen(urllib.request.Request(url, headers=UA), timeout=25)
        ct = r.headers.get("Content-Type", "")
        body = r.read(3_000_000).decode("utf-8", "replace") if "html" in ct else ""
        return r.status, body, r.geturl()
    except urllib.error.HTTPError as e:
        return e.code, "", url
    except Exception as e:
        return f"ERR {type(e).__name__}", "", url


def links(base, html):
    out = set()
    for m in re.finditer(r'(?:href|src)\s*=\s*["\']([^"\']+)["\']', html):
        u = m.group(1).strip()
        if u.startswith(("mailto:", "tel:", "javascript:", "data:", "#", "{", "$")) or "${" in u:
            continue
        u = urldefrag(urljoin(base, u))[0]
        if u.startswith("http"):
            out.add(u)
    for m in re.finditer(r'srcset\s*=\s*["\']([^"\']+)["\']', html):
        for part in m.group(1).split(","):
            p = part.strip().split(" ")[0]
            if p:
                out.add(urldefrag(urljoin(base, p))[0])
    return out


queue, seen = list(START), set(START)
while queue and len(pages) < MAX_PAGES:
    batch, queue = queue[:16], queue[16:]
    with ThreadPoolExecutor(8) as ex:
        res = list(ex.map(fetch, batch))
    for url, (code, body, final) in zip(batch, res):
        status[url] = code
        if code != 200 or not body:
            continue
        if urlparse(final).hostname not in OWN:
            continue
        pages.append(url)
        for l in links(final, body):
            refs.setdefault(l, set()).add(url)
            if l in seen:
                continue
            seen.add(l)
            path = urlparse(l).path
            is_page = urlparse(l).hostname in OWN and (path.endswith("/") or "." not in path.rsplit("/", 1)[-1] or path.endswith(".html"))
            if is_page:
                queue.append(l)

rest = [u for u in refs if u not in status]
with ThreadPoolExecutor(12) as ex:
    for u, (code, _, _) in zip(rest, ex.map(fetch, rest)):
        status[u] = code

bad_own, bad_ext = [], []
for u, code in sorted(status.items()):
    if code == 200:
        continue
    (bad_own if urlparse(u).hostname in OWN else bad_ext).append((u, code))
print(f"Crawled {len(pages)} pages, checked {len(status)} URLs.")
for title, rows in (("BROKEN on our sites", bad_own), ("External links that did not answer 200 (often bot blocking)", bad_ext)):
    print(f"\n== {title}: {len(rows)}")
    for u, code in rows:
        print(f"{code}  {u}")
        for p in sorted(refs.get(u, []))[:5]:
            print(f"      on {p}")
sys.exit(1 if bad_own else 0)
