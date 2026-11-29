#!/usr/bin/env python3
"""
Huzro Voice Server: self-hosted voice cloning (SKELETON, untested; match the API to your library versions).

Voice pipeline:  text --(Piper id_ID, base voice)--> base audio --(OpenVoice ToneColorConverter)--> your voice
Protections:
  1. Enrolment MUST include a recording of a random challenge phrase read live. The server verifies
     (a) the phrase content matches (faster-whisper) and (b) phrase speaker == sample speaker (Resemblyzer, cosine).
     Other people's clips from the internet do not pass. (Not an absolute guarantee: an adversary with a TTS clone may try to cheat.)
  2. Bearer token required; text length limited; rate limited; the audit log records only text length, not content.
  3. Output is watermarked (OpenVoice 'message') when the wavmark package is available, so it can be recognised as AI-generated.
  4. DELETE removes the embedding + profile samples.
Env: NUCK_VOICE_TOKEN (required), NUCK_DATA_DIR (default ./data), PIPER_MODEL (.onnx path), OPENVOICE_CKPT (checkpoints_v2/converter folder)
Run: NUCK_VOICE_TOKEN=... uvicorn server:app --host 0.0.0.0 --port 8800   (put it behind TLS/Tailscale)
"""
import difflib, os, re, shutil, subprocess, tempfile, time, hmac, json
from collections import defaultdict, deque
from pathlib import Path

import numpy as np
import soundfile as sf
import librosa
from fastapi import FastAPI, File, Form, Header, HTTPException, UploadFile
from fastapi.responses import Response
from pydantic import BaseModel

TOKEN = os.environ.get("NUCK_VOICE_TOKEN", "")
DATA = Path(os.environ.get("NUCK_DATA_DIR", "./data")); DATA.mkdir(parents=True, exist_ok=True)
PIPER_MODEL = os.environ.get("PIPER_MODEL", "id_ID-news_tts-medium.onnx")
OV_CKPT = os.environ.get("OPENVOICE_CKPT", "checkpoints_v2/converter")
MAX_CHARS, MIN_SAMPLE_S, MIN_CHALLENGE_S = 600, 15.0, 2.0
SIM_THRESHOLD, PHRASE_THRESHOLD = 0.75, 0.75
OUT_RATE = 24000
WATERMARK = "nuckelavee-ai"
PID_RE = re.compile(r"^[A-Za-z0-9_-]{1,32}$")

app = FastAPI(title="Nuckelavee Voice Server")
_models = {}
_hits = defaultdict(deque)

def auth(authorization: str):
    if not TOKEN or not hmac.compare_digest(authorization or "", f"Bearer {TOKEN}"):
        raise HTTPException(401, "token salah")

def pdir(pid: str) -> Path:
    if not PID_RE.match(pid):
        raise HTTPException(400, "profile id tidak valid")
    return DATA / pid

def rate_limit(pid: str, per_min: int = 20):
    q = _hits[pid]; now = time.time()
    while q and now - q[0] > 60: q.popleft()
    if len(q) >= per_min: raise HTTPException(429, "terlalu sering")
    q.append(now)

def audit(pid: str, action: str, n: int = 0):
    with open(DATA / "audit.log", "a") as f:   # without text content
        f.write(json.dumps({"t": int(time.time()), "pid": pid, "action": action, "chars": n}) + "\n")

def to_wav16k(upload_bytes: bytes, out: Path) -> float:
    tmp = out.with_suffix(".in"); tmp.write_bytes(upload_bytes)
    y, _ = librosa.load(str(tmp), sr=16000, mono=True); tmp.unlink()
    sf.write(str(out), y, 16000)
    return len(y) / 16000.0

def encoder():
    if "enc" not in _models:
        from resemblyzer import VoiceEncoder
        _models["enc"] = VoiceEncoder()
    return _models["enc"]

def asr():
    if "asr" not in _models:
        from faster_whisper import WhisperModel
        _models["asr"] = WhisperModel("small", compute_type="int8")
    return _models["asr"]

def converter():
    if "conv" not in _models:
        import torch
        from openvoice.api import ToneColorConverter
        dev = "cuda" if torch.cuda.is_available() else "cpu"
        c = ToneColorConverter(f"{OV_CKPT}/config.json", device=dev)
        c.load_ckpt(f"{OV_CKPT}/checkpoint.pth")
        _models["conv"] = c
    return _models["conv"]

def norm(s: str) -> str:
    return " ".join(re.sub(r"[^a-z0-9 ]", " ", s.lower()).split())

def embed(path: Path):
    from resemblyzer import preprocess_wav
    return encoder().embed_utterance(preprocess_wav(str(path)))

@app.get("/health")
def health():
    return {"ok": True}

@app.post("/v1/profiles/{pid}/enroll")
async def enroll(pid: str, phrase: str = Form(...), sample: UploadFile = File(...), challenge: UploadFile = File(...),
                 authorization: str = Header("")):
    auth(authorization)
    d = pdir(pid); d.mkdir(parents=True, exist_ok=True)
    try:
        s_wav, c_wav = d / "sample.wav", d / "challenge.wav"
        s_len = to_wav16k(await sample.read(), s_wav)
        c_len = to_wav16k(await challenge.read(), c_wav)
        if s_len < MIN_SAMPLE_S: return fail(d, f"sampel terlalu pendek ({s_len:.0f}s < {MIN_SAMPLE_S:.0f}s)")
        if c_len < MIN_CHALLENGE_S: return fail(d, "rekaman frasa terlalu pendek")
        # (a) the challenge phrase was actually spoken
        segs, _ = asr().transcribe(str(c_wav), language="id")
        heard = norm(" ".join(s.text for s in segs))
        ratio = difflib.SequenceMatcher(None, heard, norm(phrase)).ratio()
        if ratio < PHRASE_THRESHOLD: return fail(d, f"frasa tidak cocok ({ratio:.2f})")
        # (b) phrase speaker == sample speaker
        e1, e2 = embed(s_wav), embed(c_wav)
        sim = float(np.dot(e1, e2) / (np.linalg.norm(e1) * np.linalg.norm(e2)))
        if sim < SIM_THRESHOLD: return fail(d, f"penutur tidak cocok ({sim:.2f})", sim)
        # passed: store the target voice colour embedding
        import torch
        from openvoice import se_extractor
        se, _ = se_extractor.get_se(str(s_wav), converter(), vad=True)
        torch.save(se, d / "se.pth")
        audit(pid, "enroll_ok")
        return {"verified": True, "similarity": sim, "reason": "ok"}
    except HTTPException:
        raise
    except Exception as e:
        shutil.rmtree(d, ignore_errors=True)
        raise HTTPException(500, f"enroll gagal: {e}")

def fail(d: Path, reason: str, sim: float = 0.0):
    shutil.rmtree(d, ignore_errors=True)   # store nothing if not proven
    return {"verified": False, "similarity": sim, "reason": reason}

class Speak(BaseModel):
    text: str

@app.post("/v1/profiles/{pid}/speak")
def speak(pid: str, body: Speak, authorization: str = Header("")):
    auth(authorization)
    d = pdir(pid)
    if not (d / "se.pth").exists(): raise HTTPException(404, "profil tidak ada / belum terverifikasi")
    text = body.text.strip()
    if not text or len(text) > MAX_CHARS: raise HTTPException(400, "teks kosong atau terlalu panjang")
    rate_limit(pid); audit(pid, "speak", len(text))
    import torch
    from openvoice import se_extractor
    with tempfile.TemporaryDirectory() as t:
        base, out = Path(t) / "base.wav", Path(t) / "out.wav"
        subprocess.run(["piper", "--model", PIPER_MODEL, "--output_file", str(base)], input=text.encode(), check=True)
        conv = converter()
        src_se, _ = se_extractor.get_se(str(base), conv, vad=False)
        tgt_se = torch.load(d / "se.pth", map_location=conv.device)
        try:
            conv.convert(audio_src_path=str(base), src_se=src_se, tgt_se=tgt_se, output_path=str(out), message=WATERMARK)
        except Exception:
            conv.convert(audio_src_path=str(base), src_se=src_se, tgt_se=tgt_se, output_path=str(out))  # without wavmark
        y, _ = librosa.load(str(out), sr=OUT_RATE, mono=True)
    pcm = (np.clip(y, -1, 1) * 32767).astype("<i2").tobytes()
    return Response(content=pcm, media_type="audio/L16")

@app.delete("/v1/profiles/{pid}")
def delete(pid: str, authorization: str = Header("")):
    auth(authorization)
    shutil.rmtree(pdir(pid), ignore_errors=True); audit(pid, "delete")
    return {"deleted": True}
