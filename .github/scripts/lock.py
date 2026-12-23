"""Adds the strict security headers to a built site, just before it is uploaded: python3 lock.py <folder> [soft].
Only scripts that are in these very files may run: each inline one is named by its fingerprint, read here, so editing a page can't break it."""
import base64, glob, hashlib, os, re, sys
d, soft = sys.argv[1], "soft" in sys.argv[2:]; seen = set()
for f in glob.glob(d + "/**/*.html", recursive=True):
    for a, b in re.findall(r"<script([^>]*)>(.*?)</script>", open(f, encoding="utf8", newline="").read(), re.S):
        if "ld+json" not in a and "src=" not in a and b.strip(): seen.add("'sha256-" + base64.b64encode(hashlib.sha256(b.encode()).digest()).decode() + "'")
own = "'self' https://huzro.com"; rules = ["object-src 'none'", "base-uri 'self'", "frame-ancestors 'none'", "form-action 'self'", "upgrade-insecure-requests"]
if not soft: rules = ["default-src 'self'", "script-src 'self' https://static.cloudflareinsights.com " + " ".join(sorted(seen)), f"style-src {own} 'unsafe-inline'", f"font-src {own}", f"img-src {own} data:", f"media-src {own}", "connect-src 'self' https://api.huzro.com https://cloudflareinsights.com"] + rules
want = {"Strict-Transport-Security": "max-age=31536000", "X-Content-Type-Options": "nosniff", "Referrer-Policy": "strict-origin-when-cross-origin", "X-Frame-Options": "DENY", "Permissions-Policy": "camera=(), microphone=(), geolocation=(), payment=(), usb=()", "Cross-Origin-Opener-Policy": "same-origin-allow-popups", "Content-Security-Policy": "; ".join(rules)}
p = os.path.join(d, "_headers"); s = open(p).read() if os.path.exists(p) else ""; out, block = [], ""
for x in s.splitlines():
    if x and not x[0].isspace(): block = x.strip()
    if block == "/*" and (x.strip() == "/*" or x.split(":")[0].strip() in want): continue
    out.append(x)
rest, keep, block = [], [], None
for x in out:
    if x and not x[0].isspace(): block = x
    (rest if block else keep).append(x)
text = "\n".join(["/*"] + [f"  {k}: {v}" for k, v in want.items()] + [x for x in keep if x.strip()] + rest) + "\n"
assert all(len(x) < 2000 for x in text.splitlines()), "a header line is too long"; open(p, "w").write(text); print(d, len(seen), "inline scripts named")
