"""Black on white: turn the charcoal/silver/ember look into the two-colour one (Dec 2026).

    python3 tools/mono.py PATH [PATH ...]   files or folders; .html .css .js .svg .j2 are rewritten in place

The mapping is one table, so every page (homepages, business, privacy, blog, token, world…) gets the same colours,
and running it twice changes nothing. Fonts: the Swiss sans stack replaces Familjen Grotesk and Newsreader.
"""
import os, re, sys

HEX = {  # dark palette -> light palette
    "0E0E0D": "FFFFFF", "121211": "F5F5F4", "171716": "FFFFFF", "1C1C1B": "FFFFFF", "1B1B1A": "FFFFFF",
    "242423": "F5F5F4", "2E2E2C": "E4E4E2", "3A3A38": "D4D4D2",
    "ECECE9": "0A0A0A", "B9B9B5": "333331", "8A8A86": "6B6B68", "5E5E5B": "9A9A97",
    "FFAE2B": "0A0A0A", "D9C3A0": "6B6B68", "F2C46B": "0A0A0A", "FF8A7A": "B42318", "D98A0B": "0A0A0A",
    "232322": "F5F5F4", "FFC05A": "333331", "FF8A65": "B42318",
}
# No colour on the right is also on the left, so a second run changes nothing.
RGBA = {  # "r,g,b" inside rgb()/rgba() and in JS strings
    "236,236,233": "10,10,10", "255,174,43": "10,10,10", "14,14,13": "255,255,255",
    "217,195,160": "10,10,10", "185,185,181": "90,90,88",
}
SANS = '"Helvetica Neue",Helvetica,Arial'
FONTS = [(re.compile(r'"Familjen Grotesk"'), SANS), (re.compile(r'"Newsreader"'), SANS)]
EXTRA_CSS = """
/* mono: black on white, Swiss type (tools/mono.py) */
h1,h2,h3{font-weight:700}
.question,.panel .q,.spanel .big{font-style:normal!important;font-weight:700!important;letter-spacing:-.025em}
.btn,.navcta,.panel,.card,.roster,.stage,dialog.chat,.inp,.chips span,.biz{border-radius:2px!important}
"""
MARK = "/* mono: black on white"


def convert(s: str, css_extra: bool) -> str:
    def hx(m):
        v = m.group(1).upper()
        return "#" + HEX[v] if v in HEX else m.group(0)
    s = re.sub(r"#([0-9A-Fa-f]{6})\b", hx, s)
    for a, b in RGBA.items():
        s = re.sub(r"(rgba?\(\s*)" + a.replace(",", r"\s*,\s*") + r"(?=\s*[,)])", lambda m: m.group(1) + b, s)
        s = s.replace("'" + a + "'", "'" + b + "'")
    # the two old web fonts are no longer loaded: drop their @font-face rules and preloads first
    s = re.sub(r"@font-face\s*\{[^}]*(?:Familjen Grotesk|Newsreader)[^}]*\}\s*", "", s)
    s = re.sub(r'<link[^>]+rel="?preload"?[^>]+(?:familjen|newsreader)[^>]*>\s*', "", s, flags=re.I)
    for rx, rep in FONTS:
        s = rx.sub(rep, s)
    s = s.replace(".prose b{font-weight:500;color:#fff}", ".prose b{font-weight:600;color:var(--ink)}")
    if css_extra and MARK not in s:
        if s.rstrip().endswith("</style>") or "</style>" in s:
            s = s.replace("</style>", EXTRA_CSS + "</style>", 1)
        else:
            s = s.rstrip() + "\n" + EXTRA_CSS
    return s


def run(path: str) -> int:
    n = 0
    files = [path] if os.path.isfile(path) else [os.path.join(d, f) for d, _, fs in os.walk(path) for f in fs]
    for p in files:
        ext = p.rsplit(".", 1)[-1].lower()
        if ext not in ("html", "css", "js", "svg", "j2"):
            continue
        s = open(p, encoding="utf-8").read()
        # the extra rules go into stylesheets and into pages that carry their own <style>
        o = convert(s, css_extra=(ext == "css" or (ext in ("html", "j2") and "<style" in s)))
        if o != s:
            open(p, "w", encoding="utf-8").write(o)
            n += 1
    return n


def images(root: str) -> int:
    """Blog covers and the touch icon are pictures of the old dark look: grey them and turn them over (dark lines on
    white). A picture already light (mean above 128) is left alone, so this can run twice."""
    from PIL import Image, ImageOps
    n = 0
    names = [os.path.join(d, f) for d, _, fs in os.walk(root) for f in fs if f in ("cover.png", "apple-touch-icon.png")]
    for p in names:
        im = Image.open(p).convert("RGB")
        g = ImageOps.grayscale(im)
        if sum(g.resize((32, 32)).tobytes()) / 1024 > 128:
            continue
        ImageOps.invert(g).convert("RGB").save(p, optimize=True)
        n += 1
    return n


if __name__ == "__main__":
    total = sum(run(p) for p in sys.argv[1:])
    pics = sum(images(p) for p in sys.argv[1:] if os.path.isdir(p))
    print("mono: files changed:", total, "· pictures turned light:", pics)
