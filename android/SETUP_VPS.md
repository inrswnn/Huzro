# Setting up the VPS server (earlier Python server)

> **Note:** this guide describes the earlier Python/Docker server (`Nuckelavee-server-v0.2.0.zip`), which is **not included** in
> this repository. The current server is the Go server in [`../server`](../server); see the root `README.md` and
> `server/deploy/install.sh`. The phone-side steps (connecting the app, Telegram mode, knowledge base) still apply.

The VPS server is **optional**. Without a VPS, Huzro still runs fully on the phone. With a VPS you get:
a web dashboard, a Telegram bot that stays alive while the phone is busy/offline, task schedules and a queue, a customer-service knowledge base,
log backup, and an AI brain on the server (CPU or GPU).

The phone connects **out** to the VPS, so the phone does not need a public IP. If the VPS goes down, the phone carries on by itself.

---

## 0. Choose a VPS type

| Option | Good for | Minimum spec |
|---|---|---|
| **Hub only** (AI brain stays on a cloud API / the phone) | Dashboard, Telegram, schedules, KB | 1–2 vCPU, 2 GB RAM, Ubuntu 22.04/24.04 |
| **CPU + Ollama** | Your own text AI brain, no API costs | 4–8 vCPU, 8–16 GB RAM, 40 GB disk |
| **GPU + Ollama** | Fast AI brain + vision model (reads screenshots) | NVIDIA GPU with 12–24 GB VRAM, 60 GB disk |

Honest note: Ollama on CPU is **slow** for vision models (tens of seconds per screenshot). On a CPU VPS, let the agent use the
screen structure (fast, no images) and use a GPU or a cloud API if you often need vision. Model details are in `SETUP_OLLAMA.md`.

---

## 1. Log in to the VPS over SSH
From the phone you can use **Termux**:
```
pkg install openssh
ssh root@VPS-IP
```
(Replace `VPS-IP` with the IP from your VPS provider. Enter the root password.)

## 2. Install Docker
```
curl -fsSL https://get.docker.com | sh
```
Check: `docker compose version` should print a version.

**GPU VPS only:** make sure the NVIDIA driver and the *NVIDIA Container Toolkit* are installed (many GPU providers preinstall them).
Check with `nvidia-smi`; it should show the GPU name.

## 3. Send the server folder to the VPS
The file `Nuckelavee-server-v0.2.0.zip` is on the phone (Download folder). In Termux (a new window, not the one running SSH):
```
termux-setup-storage
scp ~/storage/downloads/Nuckelavee-server-v0.2.0.zip root@VPS-IP:/root/
```
Then on the VPS:
```
apt install -y unzip
cd /root && unzip Nuckelavee-server-v0.2.0.zip && cd server
```

## 4. Fill in the settings (.env)
```
cp .env.example .env
openssl rand -hex 24
```
Copy the `openssl` output (a random token). Open `.env`:
```
nano .env
```
- `NUCK_TOKEN=` → paste that token. **This is your server key; do not share it.**
- `BRAIN_MODE=` → `ollama` (AI brain on this VPS), `upstream` (the server forwards to an API, e.g. OpenRouter), or `off`.
- `TELEGRAM_TOKEN=` → fill in only if the bot should run on the VPS (see step 9).

Save: `Ctrl+O`, Enter, `Ctrl+X`.

## 5. Run it
Pick **one** to match your VPS type:
```
docker compose up -d --build                    # hub only
docker compose --profile cpu up -d --build      # + Ollama CPU
docker compose --profile gpu up -d --build      # + Ollama GPU
```
Check: `docker compose ps` → `nuck` is *running/healthy*.

If you use Ollama, download the model (CPU example):
```
docker compose exec ollama-cpu ollama pull qwen2.5:7b
```
(GPU: replace `ollama-cpu` with `ollama-gpu`. Model choices: `SETUP_OLLAMA.md`.)

## 6. Open the port
If the VPS uses the `ufw` firewall: `ufw allow 8787/tcp`. If your VPS provider has a firewall in its web panel, open port **8787 TCP** there.

## 7. Open the dashboard
In a browser: `http://VPS-IP:8787` → enter the token from step 4.

## 8. Connect the phone
In the Huzro app: **Settings → Control → VPS server (hybrid)**
1. **Server address**: `http://VPS-IP:8787`
2. **Server token**: the token from step 4
3. Turn on **Connect to VPS** → tap **Test** → it should show **Connected ✓**
4. Optional: **Send activity logs to the VPS** (logs show up on the dashboard) and **Use the customer-service knowledge base from the VPS**.

**AI brain on the VPS:** **Agents** tab → AI brain → add **My VPS server** → address `http://VPS-IP:8787/v1`, key = server token,
model `auto` (the server picks a text or vision model itself) → **Test**.

## 9. Telegram on the VPS (optional)
1. Set `TELEGRAM_TOKEN=` in `.env` to the token from @BotFather, then `docker compose up -d`.
2. In the app: **Settings → Control → Telegram** → choose **VPS** (bot on the server only) or **Hybrid** (server first; the phone takes over
   if the connection to the VPS drops).
3. Send `/start` to the bot **right away**. If `TELEGRAM_CHAT_ID` is empty, the first person to send `/start` becomes the owner, so
   make sure that is you, or set `TELEGRAM_CHAT_ID` to your chat ID.

One bot token must not be used in two places at once. Choose **VPS** mode once the bot runs on the server.

## 10. Customer-service knowledge base
Dashboard → **Knowledge Base** → upload price lists, product info, FAQs, policies (txt/md/csv/pdf, max 20 MB).
Test it in the **Search test** box. On the phone, turn on **Use the customer-service knowledge base from the VPS**; the agent and Autopilot use it when replying.

## 11. Schedules
Dashboard → **Schedules**: daily (time + days), once, or every N minutes. Scheduled tasks are sent to the phone; if the phone is offline,
tasks queue and are sent when the phone reconnects.

---

## HTTPS (strongly recommended)
Without HTTPS, the token and log contents travel over the internet unencrypted. You need a domain:
1. At your domain registrar, create an **A record** (e.g. `nuck.mydomain.com`) → the VPS IP.
2. In `.env`: `DOMAIN=nuck.mydomain.com` and `NUCK_PORT=127.0.0.1:8787` (port 8787 is then no longer open to the internet).
3. Run with the `tls` profile (+ the Ollama profile if you use it):
   ```
   docker compose --profile tls --profile cpu up -d --build
   ```
4. Open ports 80 and 443. In the app change the address to `https://nuck.mydomain.com` and the model to `https://nuck.mydomain.com/v1`.

## Maintenance
- **Server logs:** `docker compose logs -f nuck`
- **Update:** replace the contents of the `server` folder with the new version (do not delete `.env`) → `docker compose up -d --build`
- **Backup:** `docker compose cp nuck:/data ./backup-$(date +%F)` (task, schedule, log and KB database).
- **Stop:** `docker compose down`; your data stays safe. **Do not** use `down -v` (that deletes data and models).

## Privacy
Logs sent from the phone are stored **unencrypted** in the server database (`/data/nuckelavee.db` inside the container). On the phone the logs stay encrypted.
Do not turn on **Send activity logs to the VPS** unless you fully trust your VPS.

## Common problems
| Symptom | Cause & fix |
|---|---|
| App: "VPS token rejected" | The token in the app differs from `NUCK_TOKEN` in `.env` |
| App: "Not connected" | Port 8787 not open / wrong address / server down (`docker compose ps`) |
| The `nuck` container keeps stopping | `NUCK_TOKEN` is empty or shorter than 16 characters → `docker compose logs nuck` |
| AI brain: "AI brain unreachable" | The `cpu`/`gpu` profile is not running, or the model has not been `pull`ed |
| AI answers are very slow | The model is too big for a CPU VPS → use a smaller model (`SETUP_OLLAMA.md`) |
| Telegram error 409 / bot silent | The bot token is used on the phone and the VPS at the same time → set the app to **VPS** mode |
| Dashboard: buttons greyed out | The phone is offline; tasks still queue |
