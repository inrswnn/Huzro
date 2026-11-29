# Local AI brain with Ollama: on the phone (Termux) or on a VPS

Ollama runs AI models on your own device: no API costs, and your data does not go out to a cloud provider.
The trade-off: slower and less capable than large cloud models. Huzro can use **several brains at once**
(**Agents** tab → AI brain): for example a cloud API as the primary and Ollama as a backup, or the other way round.

---

## A. Ollama on the phone (Termux)

**Good for:** phones with 8 GB of RAM or more, light text tasks. Vision models on the phone are not recommended (very slow).

### Steps
1. Install **Termux** from F-Droid or the official Termux GitHub releases.
2. In Termux:
   ```
   pkg update && pkg install ollama
   ```
3. Start the Ollama server with an 8192 context (agent prompts are long; the default context is too small):
   ```
   termux-wake-lock
   OLLAMA_CONTEXT_LENGTH=8192 ollama serve &
   ```
4. Download a model:
   ```
   ollama pull qwen2.5:3b
   ```
5. Huzro app → **Agents** tab → AI brain → add **Ollama on the phone (Termux)** → address `http://127.0.0.1:11434/v1`,
   model `qwen2.5:3b` → **Test**.

Keep the Termux session open in the background (do not type `exit`). In **Phone Master** (itel/Infinix/Tecno) allow Termux under
*Auto-start* and turn off auto-clean; under Settings → Apps → Termux → Battery choose *Unrestricted*.

### Download failing?
If `pkg install` or `ollama pull` hangs or errors on Wi-Fi (some ISPs block the download servers), switch to **mobile data (4G)**
or briefly turn on **1.1.1.1 / WARP**, then run the command again. Interrupted downloads resume.

### Model choices on the phone
| Model | Size | Notes |
|---|---|---|
| `qwen2.5:1.5b` | ~1 GB | Fastest, enough for simple commands |
| `qwen2.5:3b` | ~1.9 GB | **Recommended** for 8 GB phones |
| `qwen2.5:7b` | ~4.7 GB | Smarter but slow; the system may force-close it when RAM is full |

### Optional: start automatically after a phone restart
Install the **Termux:Boot** add-on (same source as Termux), open it once, then in Termux:
```
mkdir -p ~/.termux/boot
printf '#!/data/data/com.termux/files/usr/bin/sh\ntermux-wake-lock\nOLLAMA_CONTEXT_LENGTH=8192 ollama serve\n' > ~/.termux/boot/ollama.sh
chmod +x ~/.termux/boot/ollama.sh
```

---

## B. Ollama on a VPS (CPU or GPU)

> This section describes the earlier Python/Docker server (`SETUP_VPS.md`), which is not included in this repository. With the Go
> server in `../server`, run Ollama on the VPS yourself and add it in the app as a Custom (OpenAI-compatible) brain.

Install the server first (`SETUP_VPS.md`), then run it with the `cpu` or `gpu` profile. The server picks the model itself when the app
uses the model `auto`: a **vision model** when there is a screenshot, a **text model** for everything else. Set both in `.env`:
```
DEFAULT_MODEL=qwen2.5:7b
VISION_MODEL=qwen2.5vl:7b
```
Download the chosen models (replace `ollama-cpu` with `ollama-gpu` on a GPU VPS):
```
docker compose exec ollama-cpu ollama pull qwen2.5:7b
docker compose exec ollama-cpu ollama pull qwen2.5vl:7b
docker compose up -d
```

### Model choices per VPS type
| VPS | Text model (`DEFAULT_MODEL`) | Vision model (`VISION_MODEL`) | Notes |
|---|---|---|---|
| CPU 4 vCPU / 8 GB | `qwen2.5:3b` | `qwen2.5vl:3b` | Vision is slow (tens of seconds per screenshot) |
| CPU 8 vCPU / 16 GB | `qwen2.5:7b` | `qwen2.5vl:7b` | Text is decent; vision is still slow |
| GPU 12–16 GB VRAM | `qwen2.5:7b` or `qwen2.5:14b` | `qwen2.5vl:7b` or `qwen3-vl:8b` | Comfortable for the screen agent |
| GPU 24 GB+ VRAM | `qwen2.5:14b` / `qwen2.5:32b` | `qwen3-vl:8b` | Fast and more accurate |

Rule of thumb: RAM/VRAM needed ≈ model file size + 1–2 GB for context. If you run two models at once (text + vision),
add both together, or use one vision model for both (set `DEFAULT_MODEL` and `VISION_MODEL` to the same model).

**Newer models:** `qwen3-vl` (2b/4b/8b/30b/32b) is also built specifically for operating phone/computer interfaces, and
`qwen3.5` (e.g. `qwen3.5:9b`, `qwen3.5:27b`) can read images too. Both can be smarter, but they have a "thinking" mode that makes answers
take longer. Try them; if they feel slow, go back to `qwen2.5`/`qwen2.5vl`.

### Context length
Set it in `.env` with `OLLAMA_CONTEXT_LENGTH` (empty = 8192 in the CPU profile, 16384 in GPU). A context that is too small truncates
the agent prompt and scrambles its decisions; one that is too large eats RAM/VRAM.

### Smarter knowledge base (optional)
The built-in KB search uses keywords. For semantic search:
```
docker compose exec ollama-cpu ollama pull nomic-embed-text
```
Set `EMBED_MODEL=nomic-embed-text` in `.env` → `docker compose up -d` → re-upload the KB documents.

---

## C. Without Ollama: the server forwards to an API
If your VPS is small but you want the API key kept off the phone, set in `.env`:
```
BRAIN_MODE=upstream
UPSTREAM_URL=https://openrouter.ai/api/v1
UPSTREAM_KEY=your-api-key
UPSTREAM_MODEL=model-name
```
Any OpenAI-compatible provider works. The phone keeps using **My VPS server** with the model `auto`.
