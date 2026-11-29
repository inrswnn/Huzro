# Huzro Voice Server (self-hosted voice cloning)

Runs on your own PC/server; voice samples are not sent to third parties and are not stored on the phone.

## Install (Python 3.9–3.10 recommended for OpenVoice)
```
pip install -r requirements.txt
pip install git+https://github.com/myshell-ai/OpenVoice.git
pip install piper-tts      # download the id_ID-news_tts-medium model (.onnx + .json) and set PIPER_MODEL
# download the OpenVoice v2 checkpoint (converter folder) and set OPENVOICE_CKPT
export NUCK_VOICE_TOKEN="a-long-random-token"
uvicorn server:app --host 0.0.0.0 --port 8800
```
Put it behind TLS or a private network (e.g. Tailscale). In the app: Settings → Voice → enter the URL (e.g. `https://your-pc:8800`) and the same token.

## How it works
- **Enroll**: the app records a sample of ≥15 s + a random phrase read live. The server verifies the phrase content (Whisper) and
  the speaker match (Resemblyzer ≥ 0.75). Failure → all data is deleted. Success → only the voice-colour embedding is stored.
- **Speak**: text → Piper (Indonesian base voice) → OpenVoice converts the voice colour to your voice → 24 kHz PCM. Output is watermarked when `wavmark` is available.
- **Delete**: removes the profile from the server. The audit log records only the time, the profile and the text length.

## Honest limitations
- This skeleton is untested; OpenVoice/Piper function names may differ between versions.
- XTTS-v2 is deliberately not used: it does not support Indonesian and has a non-commercial licence. OpenVoice (MIT) converts the *voice colour* of
  a base voice, so accent/prosody quality follows the Piper voice rather than fully imitating your way of speaking.
- Voice-owner verification stops stolen clips, but is no guarantee against an adversary who already has a real-time cloning model.
- Use it only for your own voice.
