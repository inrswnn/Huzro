#!/usr/bin/env bash
# Installs or updates huzro-server on this VPS. Run as root: bash install.sh
set -euo pipefail
cd "$(dirname "$0")"
[ "$(id -u)" -eq 0 ] || { echo "Run as root"; exit 1; }
# pick the binary for this machine (the package carries amd64 and arm64)
case "$(uname -m)" in
  x86_64|amd64) BIN=huzro-server-linux-amd64 ;;
  aarch64|arm64) BIN=huzro-server-linux-arm64 ;;
  *) BIN=huzro-server ;;
esac
[ -f "$BIN" ] || BIN=huzro-server
[ -f "$BIN" ] || { echo "huzro-server binary not found next to install.sh"; exit 1; }

id huzro >/dev/null 2>&1 || useradd --system --home /var/lib/huzro --shell /usr/sbin/nologin huzro
install -d -o huzro -g huzro -m 700 /var/lib/huzro
install -d -m 755 /opt/huzro
install -d -m 750 /etc/huzro

systemctl stop huzro 2>/dev/null || true
# Before the binary is replaced: back up the data (the 5 newest backups are kept) and the settings file, both in
# /root and readable by root only. The settings hold the keys; DATA_KEY is never changed by this script.
if [ -n "$(ls -A /var/lib/huzro 2>/dev/null)" ]; then
  BACKUP=/root/huzro-backup-$(date +%Y%m%d-%H%M%S).tgz
  if ! (umask 077 && tar -czf "$BACKUP" -C /var/lib huzro); then
    rm -f "$BACKUP"
    echo "Backup of /var/lib/huzro failed (disk full?). Nothing was changed; starting the old server again."
    systemctl start huzro 2>/dev/null || true
    exit 1
  fi
  echo "Backup: $BACKUP"
  ls -1t /root/huzro-backup-*.tgz 2>/dev/null | tail -n +6 | xargs -r rm -f
fi
if [ -f /etc/huzro/huzro.env ]; then
  install -m 600 /etc/huzro/huzro.env /root/huzro.env.backup
fi
install -m 755 "$BIN" /opt/huzro/huzro-server

if [ ! -f /etc/huzro/huzro.env ]; then
  TOKEN=$(head -c 32 /dev/urandom | od -An -tx1 | tr -d ' \n' | head -c 48)
  cat > /etc/huzro/huzro.env <<ENV
# Huzro server settings. Keep this file private.
HUZRO_TOKEN=$TOKEN
HUZRO_DATA=/var/lib/huzro
HUZRO_ADDR=127.0.0.1:8787
TZ=Asia/Jakarta
# Telegram bot (optional; only the paid Huzro server build has it, the open server ignores these). Set TELEGRAM_CHAT_ID to your own chat id, or leave it empty and send
# "/start <claim code>" to the bot; the code is printed in the log: journalctl -u huzro | grep claim
TELEGRAM_TOKEN=
TELEGRAM_CHAT_ID=
DEFAULT_DEVICE=
# AI brain: off | upstream | ollama
BRAIN_MODE=off
UPSTREAM_URL=
UPSTREAM_KEY=
UPSTREAM_MODEL=
ENV
  NEW=1
fi
# Digital World settings (added on upgrade if missing; existing values are never changed)
grep -q '^WORLD_TICK_MIN=' /etc/huzro/huzro.env || cat >> /etc/huzro/huzro.env <<'ENV'
# Digital World: minutes between world ticks (0 = off), public read-only view, AI dialogue
WORLD_TICK_MIN=10
PUBLIC_WORLD=on
WORLD_AI=off
ENV
# Security settings (1.3.0; added on upgrade if missing)
if ! grep -q '^DATA_KEY=' /etc/huzro/huzro.env; then
  KEY=$(head -c 32 /dev/urandom | od -An -tx1 | tr -d ' \n')
  cat >> /etc/huzro/huzro.env <<ENV
# Key that encrypts memory exports at rest. Back it up: without it, stored memory cannot be read.
DATA_KEY=$KEY
ENV
fi
grep -q '^TRUST_PROXY_HEADER=' /etc/huzro/huzro.env || cat >> /etc/huzro/huzro.env <<'ENV'
# Header with the real client address, set ONLY if a proxy you control sets it (Cloudflare: CF-Connecting-IP).
TRUST_PROXY_HEADER=
# Per-buyer limits: storage (MB) and AI gateway requests per day
ACCOUNT_QUOTA_MB=512
MEMBER_AI_DAILY=200
ENV
# Waitlist (1.4.0): extra sites allowed to post sign-ups, comma separated (huzro.com and *.huzro.com always are)
grep -q '^WAITLIST_ORIGINS=' /etc/huzro/huzro.env || cat >> /etc/huzro/huzro.env <<'ENV'
WAITLIST_ORIGINS=
ENV
# Resident chat (1.5.0): visitors chat with the Digital World's residents on huzro.com.
grep -q '^CHAT_MODEL=' /etc/huzro/huzro.env || cat >> /etc/huzro/huzro.env <<'ENV'
# Chat with residents: OpenAI-compatible endpoint, key, model, and daily limits (per visitor, whole site)
CHAT_URL=https://router.classai.id/v1
CHAT_KEY=
CHAT_MODEL=minimax-m2.7
CHAT_DAILY=5
CHAT_GLOBAL_DAILY=2000
ENV
# 1.5.1: five chats per visitor a day (only replaces the old default, never a value you chose), and dialogues
sed -i 's/^CHAT_DAILY=20$/CHAT_DAILY=5/' /etc/huzro/huzro.env
grep -q '^WORLD_DIALOGUE=' /etc/huzro/huzro.env || cat >> /etc/huzro/huzro.env <<'ENV'
# Residents' conversations written by the chat model (on/off) and how many per hour
WORLD_DIALOGUE=on
DIALOGUE_PER_HOUR=12
ENV
# WhatsApp (1.6.0; paid Huzro server build only, the open server ignores these). Added on upgrade if missing.
grep -q '^WHATSAPP=' /etc/huzro/huzro.env || cat >> /etc/huzro/huzro.env <<'ENV'
# WhatsApp channel through linked devices: on/off. WA_MEMBERS=on also lets buyer accounts link their own number.
WHATSAPP=on
ENV
# Buyers may link their own number (on). Set only when missing or empty; a value you chose is never changed.
if ! grep -q '^WA_MEMBERS=' /etc/huzro/huzro.env; then echo 'WA_MEMBERS=on' >> /etc/huzro/huzro.env
elif grep -q '^WA_MEMBERS=$' /etc/huzro/huzro.env; then sed -i 's/^WA_MEMBERS=$/WA_MEMBERS=on/' /etc/huzro/huzro.env; fi
# A chat.key file next to this script fills CHAT_KEY once, then is removed from the VPS.
if [ -s chat.key ]; then
  KEY=$(tr -d ' \r\n' < chat.key)
  if [ -n "$KEY" ] && grep -q '^CHAT_KEY=$' /etc/huzro/huzro.env; then
    sed -i "s|^CHAT_KEY=$|CHAT_KEY=$KEY|" /etc/huzro/huzro.env
    echo "CHAT_KEY set"
  fi
  rm -f chat.key
fi
# Behind a Cloudflare Tunnel every request reaches the server from cloudflared on 127.0.0.1, so per-visitor
# limits (waitlist, invites) need the visitor address Cloudflare sends. Only filled in when the setting is
# empty and cloudflared runs on this machine; a value you set yourself is never changed.
if grep -q '^TRUST_PROXY_HEADER=$' /etc/huzro/huzro.env && systemctl is-active --quiet cloudflared 2>/dev/null; then
  sed -i 's/^TRUST_PROXY_HEADER=$/TRUST_PROXY_HEADER=CF-Connecting-IP/' /etc/huzro/huzro.env
  echo "TRUST_PROXY_HEADER set to CF-Connecting-IP (cloudflared found)"
fi
chmod 600 /etc/huzro/huzro.env

cat > /etc/systemd/system/huzro.service <<'UNIT'
[Unit]
Description=Huzro server
After=network-online.target
Wants=network-online.target

[Service]
User=huzro
Group=huzro
EnvironmentFile=/etc/huzro/huzro.env
Environment=GOMEMLIMIT=200MiB
ExecStart=/opt/huzro/huzro-server
Restart=always
RestartSec=3
MemoryMax=350M
NoNewPrivileges=true
ProtectSystem=strict
ProtectHome=true
PrivateTmp=true
PrivateDevices=true
ReadWritePaths=/var/lib/huzro
ProtectKernelTunables=true
ProtectKernelModules=true
ProtectControlGroups=true
RestrictSUIDSGID=true
LockPersonality=true

[Install]
WantedBy=multi-user.target
UNIT

systemctl daemon-reload
systemctl enable --now huzro
# wait for the server: the first start after an upgrade runs database migrations and can take a while
wait_up() { for _ in $(seq 1 30); do curl -fsS http://127.0.0.1:8787/healthz >/dev/null 2>&1 && return 0; systemctl is-active --quiet huzro || return 1; sleep 1; done; return 1; }
if ! wait_up; then
  # Some container VPSes do not allow systemd sandboxing; fall back to a plain service.
  sed -i '/^\(ProtectSystem\|ProtectHome\|PrivateTmp\|PrivateDevices\|ReadWritePaths\|ProtectKernelTunables\|ProtectKernelModules\|ProtectControlGroups\)=/d' /etc/systemd/system/huzro.service
  systemctl daemon-reload
  systemctl restart huzro
  wait_up || true
fi
if curl -fsS http://127.0.0.1:8787/healthz >/dev/null; then
  echo "HUZRO-OK  $(/opt/huzro/huzro-server -version)"
else
  echo "Server did not start. Logs:"; journalctl -u huzro -n 30 --no-pager; exit 1
fi
# WhatsApp check (paid build): the channel logs "whatsapp: channel on" once it is up. The server stays up either way.
if grep -q '^WHATSAPP=on$' /etc/huzro/huzro.env; then
  STARTED=$(systemctl show huzro -p ActiveEnterTimestamp --value)
  WA=""
  for _ in $(seq 1 20); do
    WA=$(journalctl -u huzro --since "$STARTED" --no-pager -o cat 2>/dev/null | grep 'whatsapp: channel' | tail -n 1 || true)
    [ -n "$WA" ] && break
    sleep 1
  done
  case "$WA" in
    *"whatsapp: channel on"*) echo "WHATSAPP-OK" ;;
    "") echo "WhatsApp: no channel line in the log (this build may not have WhatsApp)." ;;
    *) echo "WHATSAPP-OFF  $WA" ;;
  esac
fi
if [ "${NEW:-0}" = 1 ]; then
  echo
  echo "Your server token (keep it secret, the app needs it):"
  grep '^HUZRO_TOKEN=' /etc/huzro/huzro.env | cut -d= -f2
fi
