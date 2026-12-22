"""Crawl huzro.com, its language hosts, legacy.huzro.com, sekar.huzro.com and ai.huzro.com and list every link that ends in an error.
Only our own hosts are crawled; links to other sites are not fetched."""
import re, sys, html, urllib.request, urllib.error, concurrent.futures as cf
from urllib.parse import urljoin, urldefrag, urlsplit

OURS = {'huzro.com', 'www.huzro.com', 'id.huzro.com', 'ko.huzro.com', 'hi.huzro.com', 'zh.huzro.com',
        'legacy.huzro.com', 'sekar.huzro.com', 'ai.huzro.com'}
START = ['https://huzro.com/', 'https://id.huzro.com/', 'https://huzro.com/sitemap.xml', 'https://id.huzro.com/sitemap.xml',
         'https://legacy.huzro.com/', 'https://legacy.huzro.com/sitemap.xml', 'https://sekar.huzro.com/', 'https://ai.huzro.com/']
LINK = re.compile(r'''(?:href|src|action)\s*=\s*["']([^"']+)["']|url\(["']?([^"')]+)|<loc>([^<]+)</loc>|<xhtml:link[^>]*href="([^"]+)"''', re.I)
UA = {'User-Agent': 'huzro-link-check/1.0'}

def fetch(url):
    req = urllib.request.Request(url, headers=UA)
    try:
        with urllib.request.urlopen(req, timeout=25) as r:
            ctype = r.headers.get('Content-Type', '')
            body = r.read().decode('utf-8', 'ignore') if any(t in ctype for t in ('html', 'xml', 'css')) else ''
            return r.status, r.geturl(), body
    except urllib.error.HTTPError as e:
        return e.code, url, ''
    except Exception as e:
        return 'ERR ' + type(e).__name__ + ': ' + str(e)[:80], url, ''

seen, refs, status = set(), {}, {}
todo = list(START)
for u in START: refs.setdefault(u, set()).add('(start)')
with cf.ThreadPoolExecutor(8) as ex:
    while todo:
        batch = [u for u in dict.fromkeys(todo) if u not in seen]
        todo = []
        for u in batch: seen.add(u)
        for u, (st, final, body) in zip(batch, ex.map(fetch, batch)):
            status[u] = (st, final)
            if st != 200 or urlsplit(final).hostname not in OURS: continue
            for m in LINK.finditer(body):
                v = html.unescape(next(g for g in m.groups() if g)).strip()
                if v.startswith(('/cdn-cgi/', 'mailto:', 'tel:', 'data:', 'javascript:', '#', '{')): continue
                a = urldefrag(urljoin(final, v))[0]
                sp = urlsplit(a)
                if sp.scheme not in ('http', 'https') or sp.hostname not in OURS: continue
                if 'check=' in sp.query: continue
                refs.setdefault(a, set()).add(final)
                if a not in seen: todo.append(a)

bad = {u: s for u, s in status.items() if s[0] != 200}
redir = {u: s[1] for u, s in status.items() if s[0] == 200 and s[1].rstrip('/') != u.rstrip('/')}
print(f'Checked {len(status)} addresses on our hosts.')
for host in sorted({urlsplit(u).hostname for u in status}):
    n = sum(1 for u in status if urlsplit(u).hostname == host)
    b = sum(1 for u in bad if urlsplit(u).hostname == host)
    print(f'  {host}: {n} checked, {b} broken')
print(f'Redirected to a working page: {len(redir)}')
for u in sorted(redir)[:40]: print('  ', u, '->', redir[u])
print(f'Broken: {len(bad)}')
for u in sorted(bad):
    print(f'  {bad[u][0]}  {u}')
    for r in sorted(refs.get(u, []))[:3]: print(f'        linked from {r}')
open('broken.txt', 'w').write('\n'.join(f'{bad[u][0]} {u}' for u in sorted(bad)))
sys.exit(1 if bad else 0)
