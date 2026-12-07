"""Undo what Cloudflare injects at the edge, so mirrored HTML matches what was uploaded.

- email obfuscation: /cdn-cgi/l/email-protection#HEX links and __cf_email__ spans back to plain addresses
- the email-decode script and the Web Analytics beacon (the zone injects both again on every response)
"""
import os, re, sys, shutil

ROOT = sys.argv[1]


def dec(h):
    b = bytes.fromhex(h)
    k = b[0]
    return "".join(chr(x ^ k) for x in b[1:])


n = 0
for d, _, fs in os.walk(ROOT):
    for f in fs:
        if not f.endswith(".html"):
            continue
        p = os.path.join(d, f)
        s = open(p, encoding="utf-8").read()
        o = s
        s = re.sub(r'href="/cdn-cgi/l/email-protection#([0-9a-f]+)"', lambda m: 'href="mailto:' + dec(m.group(1)) + '"', s)
        s = re.sub(r'<(span|a) class="__cf_email__"[^>]*data-cfemail="([0-9a-f]+)"[^>]*>\[email&#160;protected\]</\1>',
                   lambda m: dec(m.group(2)), s)
        s = re.sub(r'<script data-cfasync="false" src="/cdn-cgi/scripts/[^"]+/email-decode\.min\.js"></script>', "", s)
        s = re.sub(r'<script[^>]*src="https://static\.cloudflareinsights\.com/beacon\.min\.js[^"]*"[^>]*></script>', "", s)
        if s != o:
            open(p, "w", encoding="utf-8").write(s)
            n += 1
cdn = os.path.join(ROOT, "cdn-cgi")
if os.path.isdir(cdn):
    shutil.rmtree(cdn)
left = []
for d, _, fs in os.walk(ROOT):
    for f in fs:
        if f.endswith(".html") and re.search(r"cdn-cgi|__cf_email__|cloudflareinsights", open(os.path.join(d, f), encoding="utf-8").read()):
            left.append(os.path.join(d, f))
print("cleaned", n, "files; still injected:", left[:5])
