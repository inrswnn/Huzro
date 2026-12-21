"""Film the "how it works" video for the business page: python3 film.py id  (or en).

The screens are rendered from the Huzro desktop and phone apps with sample data (scratch screenshot tests in the
huzro-app repo) and put in img/ as dk_manajer_<lang>.jpg, dk_tim_<lang>.jpg, dk_laporan_<lang>.jpg (1920x1200) and
hp_setujui_<lang>.jpg (1233x2673); they are not kept in this repo.

Steps film.html's clock frame by frame (30 fps), then encodes huzro-business-<lang>.mp4 next to this file.
Upload the mp4 and a poster frame (ffmpeg -ss 16 -i X.mp4 -frames:v 1 -q:v 4 X.jpg) to /business/ on huzro.com.
"""
import os, shutil, subprocess, sys
from playwright.sync_api import sync_playwright

HERE = os.path.dirname(os.path.abspath(__file__))
lang = sys.argv[1] if len(sys.argv) > 1 else "id"
fps = 30
frames = f"/tmp/frames_{lang}"
shutil.rmtree(frames, ignore_errors=True)
os.makedirs(frames)
with sync_playwright() as p:
    b = p.chromium.launch()
    pg = b.new_page(viewport={"width": 1080, "height": 1350})
    pg.goto(f"file://{HERE}/film.html?lang={lang}")
    pg.evaluate("window.ready")
    for i in range(int(pg.evaluate("DURATION") * fps)):
        pg.evaluate(f"render({i / fps})")
        pg.screenshot(path=f"{frames}/{i:05d}.jpg", type="jpeg", quality=92)
    b.close()
out = os.path.join(HERE, f"huzro-business-{lang}.mp4")
tmp = out[:-4] + ".part.mp4"
r = subprocess.run(["ffmpeg", "-y", "-loglevel", "error", "-framerate", str(fps), "-i", f"{frames}/%05d.jpg", "-c:v", "libx264",
                    "-preset", "veryfast", "-crf", "24", "-pix_fmt", "yuv420p", "-movflags", "+faststart", tmp])
if r.returncode == 0:
    os.rename(tmp, out)
    print("done", out)
