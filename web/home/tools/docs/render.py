# Inter fonts in fonts/ are from @fontsource/inter (SIL Open Font License, fonts/OFL.txt).
"""Render the two Huzro documents to A4 PDFs (black on white, Inter), then page images for the website.

python3 render.py  ->  out/<slug>.pdf, out/<slug>/p<N>.webp
"""
import html, os, re, subprocess, sys
from pathlib import Path

sys.path.insert(0, os.path.dirname(__file__))
from content import COMPANY, PROPOSAL
from content_en import COMPANY_EN, PROPOSAL_EN

DOCS = (COMPANY, PROPOSAL, COMPANY_EN, PROPOSAL_EN)

HERE = Path(__file__).parent
LOGOS = HERE.parent.parent / "logos"
OUT = HERE / "out"
sys.path.insert(0, str(HERE.parent.parent))
from build import LOGO_ROWS  # same logos as the "works with" strip

MARK = ('<svg viewBox="0 0 200 200" class="mark"><g fill="none" stroke="#0A0A0A" stroke-width="15" stroke-linecap="round" '
        'stroke-linejoin="round"><path d="M48 34V166M152 34V166"/><path d="M48 100C72 64 88 64 100 100S128 136 152 100"/>'
        '<path d="M48 100C72 136 88 136 100 100S128 64 152 100"/></g></svg>')

CSS = """
@font-face { font-family: HI; font-weight: 400; src: url(file://{FONTS}/inter-latin-400-normal.woff2); }
@font-face { font-family: HI; font-weight: 500; src: url(file://{FONTS}/inter-latin-500-normal.woff2); }
@font-face { font-family: HI; font-weight: 600; src: url(file://{FONTS}/inter-latin-600-normal.woff2); }
@font-face { font-family: HI; font-weight: 700; src: url(file://{FONTS}/inter-latin-700-normal.woff2); }
@page { size: A4; margin: 22mm 20mm 20mm 20mm; }
@page :first { margin: 0; }
* { box-sizing: border-box; }
html { -webkit-print-color-adjust: exact; }
body { margin: 0; font-family: HI, "Helvetica Neue", Helvetica, Arial, sans-serif; color: #0A0A0A; font-size: 10pt;
       line-height: 1.55; }
.cover { height: 297mm; padding: 20mm 20mm 16mm; display: flex; flex-direction: column; page-break-after: always; }
.brand { display: flex; align-items: center; gap: 9px; font: 700 15pt/1 HI, sans-serif; letter-spacing: -.01em; }
.brand .mark { width: 30px; height: 30px; }
.cover h1 { font: 700 64pt/0.98 HI, sans-serif; letter-spacing: -.035em; margin: 34mm 0 9mm; }
.cover .sub { font-size: 14pt; line-height: 1.45; color: #333331; max-width: 128mm; margin: 0; }
.works { margin-top: auto; }
.works h3 { font: 600 9pt/1 HI, sans-serif; color: #6B6B68; margin: 0 0 6mm; letter-spacing: 0; }
.grid { display: grid; grid-template-columns: repeat(6, 1fr); border-top: 0.6pt solid #D4D4D2; border-left: 0.6pt solid #D4D4D2; }
.grid div { height: 19mm; display: flex; align-items: center; justify-content: center;
            border-right: 0.6pt solid #D4D4D2; border-bottom: 0.6pt solid #D4D4D2; }
.grid img { max-width: 26mm; filter: grayscale(1) contrast(1.05); opacity: .8; }
.foot { display: flex; justify-content: space-between; margin-top: 12mm; padding-top: 4mm; border-top: 1.2pt solid #0A0A0A;
        font-size: 9pt; font-weight: 500; }
h2 { font: 700 19pt/1.15 HI, sans-serif; letter-spacing: -.02em; margin: 11mm 0 4mm; padding-top: 4mm;
     border-top: 1.2pt solid #0A0A0A; break-after: avoid; }
body > section:first-of-type > h2:first-child { margin-top: 0; }
section { }
.brk { break-before: page; height: 0; }
.brk + h2, .brk + h4 { margin-top: 0; }
table.t { break-inside: avoid; }
.lead, p, ul, .kv, .cols, .note { break-inside: avoid; }
h4 { font: 700 11.5pt/1.3 HI, sans-serif; margin: 7mm 0 2.5mm; break-after: avoid; }
p { margin: 0 0 3mm; max-width: 150mm; }
.lead { font-size: 13pt; line-height: 1.45; letter-spacing: -.005em; margin-bottom: 5mm; max-width: 155mm; }
ul { margin: 0 0 3mm; padding-left: 0; list-style: none; }
ul li { padding-left: 5mm; position: relative; margin-bottom: 1.5mm; max-width: 150mm; }
ul li::before { content: ""; position: absolute; left: 0; top: .62em; width: 2.2mm; height: 0.9pt; background: #0A0A0A; }
ol.steps { list-style: none; counter-reset: s; margin: 0 0 4mm; padding: 0; }
ol.steps li { counter-increment: s; display: grid; grid-template-columns: 10mm 1fr; padding: 3mm 0; border-bottom: 0.6pt solid #D4D4D2;
              break-inside: avoid; }
ol.steps li:first-child { border-top: 0.6pt solid #D4D4D2; }
ol.steps li::before { content: counter(s); font: 700 13pt/1.2 HI, sans-serif; }
ol.steps.plain li::before { content: "—"; font-weight: 400; color: #9A9A97; }
ol.steps b, dl dt, .cols b { display: block; font-weight: 700; margin-bottom: .6mm; }
dl { margin: 0 0 4mm; break-inside: avoid; }
.price + p, .note { break-before: avoid; }
dl div { display: grid; grid-template-columns: 46mm 1fr; gap: 5mm; padding: 3mm 0; border-bottom: 0.6pt solid #D4D4D2; break-inside: avoid; }
dl div:first-child { border-top: 0.6pt solid #D4D4D2; }
dl dd { margin: 0; }
.kv { border-collapse: collapse; width: 100%; margin: 2mm 0 4mm; }
.kv td { padding: 2.6mm 0; border-bottom: 0.6pt solid #D4D4D2; vertical-align: top; }
.kv tr:first-child td { border-top: 0.6pt solid #D4D4D2; }
.kv td:first-child { width: 46mm; color: #6B6B68; }
.kv td:last-child { font-weight: 600; }
.kv a { color: inherit; text-decoration: none; }
table.t { border-collapse: collapse; width: 100%; margin: 2mm 0 4mm; font-size: 9pt; line-height: 1.45; }
table.t th { text-align: left; font-weight: 700; padding: 2.4mm 3mm 2.4mm 0; border-bottom: 1.2pt solid #0A0A0A; }
table.t td { padding: 2.6mm 3mm 2.6mm 0; border-bottom: 0.6pt solid #D4D4D2; vertical-align: top; }
table.t tr { break-inside: avoid; }
table.t td:first-child { font-weight: 600; }
table.t tr.hl td { background: #F5F5F4; }
table.t tr.hl td:first-child { padding-left: 2mm; }
table.t tr.sum td { font-weight: 700; border-top: 1.2pt solid #0A0A0A; }
table.t td small { display: block; font-weight: 400; color: #6B6B68; }
.cols { display: grid; grid-template-columns: repeat(3, 1fr); gap: 0; margin: 1mm 0 4mm; border-top: 0.6pt solid #D4D4D2; }
.cols > div { padding: 3mm 4mm 3mm 0; break-inside: avoid; }
.cols > div + div { padding-left: 4mm; border-left: 0.6pt solid #D4D4D2; }
.note { font-size: 9pt; color: #333331; background: #F5F5F4; padding: 3mm 4mm; border-radius: 2px; max-width: none; }
.price { display: grid; grid-template-columns: auto 1fr; gap: 8mm; align-items: end; border: 1.2pt solid #0A0A0A; border-radius: 2px;
         padding: 6mm 7mm; margin: 1mm 0 6mm; break-inside: avoid; }
.price .n { font: 700 34pt/0.95 HI, sans-serif; letter-spacing: -.03em; }
.price .n small { display: block; font: 500 9pt/1.4 HI, sans-serif; letter-spacing: 0; color: #6B6B68; margin-bottom: 2mm; }
.price p { margin: 0; font-size: 9.5pt; }
.price s { color: #6B6B68; }
.tl { margin: 1mm 0 4mm; }
.tl div { display: grid; grid-template-columns: 30mm 1fr; padding: 0 0 4mm 6mm; position: relative; break-inside: avoid; }
.tl div::before { content: ""; position: absolute; left: 0; top: 1.5mm; width: 2.2mm; height: 2.2mm; background: #0A0A0A; border-radius: 50%; }
.tl div::after { content: ""; position: absolute; left: 1mm; top: 4.5mm; bottom: -0.5mm; width: 0.6pt; background: #9A9A97; }
.tl div:last-child::after { display: none; }
.tl b { font-weight: 700; }
"""


def esc(s):
    return html.escape(s)


def cell(s):
    parts = s.split("\n")
    if len(parts) == 2 and not parts[0].startswith(("Pro", "Max")):
        return f"{esc(parts[0])}<small>{esc(parts[1])}</small>"
    return "<br>".join(esc(p) for p in parts)


def link(v):
    """Clickable values in the PDF: WhatsApp numbers, email and huzro.com addresses."""
    out = []
    for part in v.split(" / "):
        if re.fullmatch(r"08[0-9-]+", part):
            out.append(f'<a href="https://wa.me/62{part[1:].replace("-", "")}">{esc(part)}</a>')
        elif re.fullmatch(r"\+62 [0-9-]+", part):
            out.append(f'<a href="https://wa.me/62{part[4:].replace("-", "")}">{esc(part)}</a>')
        elif "@huzro.com" in part:
            out.append(f'<a href="mailto:{part}">{esc(part)}</a>')
        elif re.fullmatch(r"(ai\.)?huzro\.com(/[a-z/]*)?", part):
            out.append(f'<a href="https://{part}">{esc(part)}</a>')
        else:
            out.append(esc(part))
    return " / ".join(out)


def block(b):
    k = b[0]
    if k == "brk":
        return '<div class="brk"></div>'
    if k == "h":
        return f"<h2>{esc(b[1])}</h2>"
    if k == "h2":
        return f"<h4>{esc(b[1])}</h4>"
    if k == "p":
        return f"<p>{esc(b[1])}</p>"
    if k == "lead":
        return f'<p class="lead">{esc(b[1])}</p>'
    if k == "note":
        return f'<p class="note">{esc(b[1])}</p>'
    if k == "ul":
        return "<ul>" + "".join(f"<li>{esc(x)}</li>" for x in b[1]) + "</ul>"
    if k == "ol":
        cls = "steps plain" if len(b) > 2 else "steps"
        return f'<ol class="{cls}">' + "".join(f"<li><div><b>{esc(t)}</b>{esc(d)}</div></li>" for t, d in b[1]) + "</ol>"
    if k == "defs":
        return "<dl>" + "".join(f"<div><dt>{esc(t)}</dt><dd>{esc(d)}</dd></div>" for t, d in b[1]) + "</dl>"
    if k == "kv":
        return '<table class="kv">' + "".join(f"<tr><td>{esc(a)}</td><td>{link(v)}</td></tr>" for a, v in b[1]) + "</table>"
    if k == "cols":
        return '<div class="cols">' + "".join(f"<div><b>{esc(t)}</b>{esc(d)}</div>" for t, d in b[1]) + "</div>"
    if k == "table":
        head, rows, widths = b[1], b[2], b[3]
        flag = b[4] if len(b) > 4 else ""
        cg = "".join(f'<col style="width:{w}%">' for w in widths)
        th = "".join(f"<th>{esc(h)}</th>" for h in head)
        def cls(i):
            if flag == "hl" and i == 0:
                return ' class="hl"'
            if flag == "sum" and i >= len(rows) - 2:
                return ' class="sum"'
            return ""
        tb = "".join(f"<tr{cls(i)}>" + "".join(f"<td>{cell(c)}</td>" for c in r) + "</tr>" for i, r in enumerate(rows))
        size = ' style="font-size:8.4pt"' if len(head) >= 5 else ""
        return f'<table class="t"{size}><colgroup>{cg}</colgroup><thead><tr>{th}</tr></thead><tbody>{tb}</tbody></table>'
    if k == "price":
        _, label, big, before, struck, after = b
        return (f'<div class="price"><div class="n"><small>{esc(label)}</small>{esc(big)}</div>'
                f'<p>{esc(before)}<s>{esc(struck)}</s>{esc(after)}</p></div>')
    if k == "timeline":
        return '<div class="tl">' + "".join(f"<div><b>{esc(t)}</b><span>{esc(d)}</span></div>" for t, d in b[1]) + "</div>"
    raise ValueError(k)


def logos_grid():
    cells = []
    for row in LOGO_ROWS:
        for img, alt, h in row:
            if alt in ("Kypso", "Bukalapak"):  # eighteen logos fill three rows of six
                continue
            px = round(h * 0.82)
            cells.append(f'<div><img src="file://{LOGOS / img}" alt="{esc(alt)}" style="height:{px}px"></div>')
    return '<div class="grid">' + "".join(cells) + "</div>"


def page(doc):
    secs = "".join("<section>" + "".join(block(b) for b in s) + "</section>" for s in doc["sections"])
    return f"""<!doctype html><html lang="{doc['lang']}"><head><meta charset="utf-8"><title>Huzro — {esc(doc['title'])}</title>
<style>{CSS.replace("{FONTS}", str(HERE / "fonts"))}</style></head><body>
<div class="cover"><div class="brand">{MARK}Huzro</div>
<h1>{esc(doc['title'])}</h1><p class="sub">{esc(doc['cover_sub'])}</p>
<div class="works"><h3>{esc(doc['works'])}</h3>{logos_grid()}</div>
<div class="foot"><span>{esc(doc['edition'])}</span><span>huzro.com</span></div></div>
{secs}</body></html>"""


FOOTER = ('<div style="width:100%;padding:0 20mm;font:500 7.5pt HI,Helvetica,Arial,sans-serif;color:#6B6B68;'
          'display:flex;justify-content:space-between"><span>{run}</span><span class="pageNumber"></span></div>')


def main():
    from playwright.sync_api import sync_playwright
    OUT.mkdir(exist_ok=True)
    with sync_playwright() as p:
        b = p.chromium.launch()
        pg = b.new_page()
        for doc in DOCS:
            src = OUT / f"{doc['slug']}.html"
            src.write_text(page(doc))
            pg.goto(f"file://{src}")
            pg.wait_for_load_state("networkidle")
            pdf = OUT / f"{doc['slug']}.pdf"
            pg.pdf(path=str(pdf), format="A4", print_background=True, prefer_css_page_size=True,
                   display_header_footer=True, header_template="<span></span>",
                   footer_template=FOOTER.format(run=esc(doc["running"])))
            from pypdf import PdfReader, PdfWriter
            bare = OUT / "_cover.pdf"
            pg.pdf(path=str(bare), format="A4", print_background=True, prefer_css_page_size=True, page_ranges="1")
            w = PdfWriter()
            w.append(str(bare))
            w.append(str(pdf), pages=(1, len(PdfReader(str(pdf)).pages)))
            bare.unlink()
            w.add_metadata({"/Title": f"Huzro {doc['title']}", "/Author": "Huzro", "/Creator": "Huzro", "/Producer": "Huzro"})
            w.write(str(pdf))
            print(pdf, subprocess.run(["pdfinfo", str(pdf)], capture_output=True, text=True).stdout.split("Pages:")[1].split()[0], "pages")
        b.close()


if __name__ == "__main__" and len(sys.argv) == 1:
    main()


def web(dest=str(HERE.parent.parent / "docs")):
    """Pages as WebP for the reader pages, plus the PDF, into the site source."""
    import glob, shutil
    from PIL import Image
    for doc in DOCS:
        pdf = OUT / f"{doc['slug']}.pdf"
        d = Path(dest) / doc["slug"]
        shutil.rmtree(d, ignore_errors=True)
        d.mkdir(parents=True)
        tmp = OUT / "_png"
        shutil.rmtree(tmp, ignore_errors=True)
        tmp.mkdir()
        subprocess.run(["pdftoppm", "-png", "-r", "150", str(pdf), str(tmp / "p")], check=True)
        for i, f in enumerate(sorted(glob.glob(str(tmp / "p-*.png"))), 1):
            Image.open(f).convert("RGB").save(d / f"p{i}.webp", "WEBP", quality=80, method=6)
        shutil.rmtree(tmp)
        shutil.copy(pdf, Path(dest) / f"{doc['slug']}.pdf")
        print(d, len(list(d.glob("*.webp"))), "pages")


if __name__ == "__main__" and len(sys.argv) > 1 and sys.argv[1] == "web":
    web()
