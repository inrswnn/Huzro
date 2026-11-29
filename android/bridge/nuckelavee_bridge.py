#!/usr/bin/env python3
"""
Nuckelavee Bridge (Raspberry Pi) — KERANGKA, belum diuji pada perangkat keras.

Peran: HP dipasangkan ke Pi sebagai perangkat suara Bluetooth (HFP). Pi menangkap suara penelepon,
memotongnya per ucapan (VAD energi sederhana) dan mengirim ke HP lewat WebSocket; audio balasan dari HP
diputar ke penelepon. Pi TIDAK menyimpan rahasia/vault, hanya meneruskan audio.

Kebutuhan: pip install websockets ; BlueZ + (bluez-alsa atau PipeWire) agar HFP muncul sebagai perangkat ALSA.
Env: NUCK_PHONE_WS=ws://IP_HP:8765  NUCK_TOKEN=<token sama dengan di aplikasi>
     NUCK_CAPTURE_DEV / NUCK_PLAY_DEV (opsional, nama perangkat ALSA)
"""
import asyncio, base64, json, math, os, struct, subprocess

PHONE = os.environ["NUCK_PHONE_WS"]
TOKEN = os.environ["NUCK_TOKEN"]
PING_SEC = 15
RATE_IN, FRAME_MS = 16000, 20
FRAME_BYTES = RATE_IN * 2 * FRAME_MS // 1000
SPEECH_RMS, END_SILENCE_FRAMES = 600, 35  # ~700 ms hening menutup satu ucapan

def cmd(base, dev):
    return base + (["-D", dev] if dev else [])

def rms(buf):
    n = len(buf) // 2
    if n == 0:
        return 0
    s = struct.unpack("<%dh" % n, buf[: n * 2])
    return math.sqrt(sum(x * x for x in s) / n)

async def capture_loop(ws, state):
    proc = await asyncio.create_subprocess_exec(
        *cmd(["arecord", "-q", "-f", "S16_LE", "-r", str(RATE_IN), "-c", "1", "-t", "raw"], os.environ.get("NUCK_CAPTURE_DEV")),
        stdout=asyncio.subprocess.PIPE)
    seg, silent, talking = bytearray(), 0, False
    while True:
        frame = await proc.stdout.readexactly(FRAME_BYTES)
        if state["agent_speaking"]:
            seg.clear(); talking = False; continue  # jangan menangkap suara agen sendiri
        if rms(frame) > SPEECH_RMS:
            talking, silent = True, 0
            seg += frame
        elif talking:
            silent += 1; seg += frame
            if silent >= END_SILENCE_FRAMES:
                await ws.send(json.dumps({"type": "audio_in", "pcm": base64.b64encode(bytes(seg)).decode()}))
                seg.clear(); talking = False

async def play_loop(ws, state):
    player = None
    async for raw in ws:
        m = json.loads(raw)
        t = m.get("type")
        if t == "pong":
            continue
        if t == "audio_out":
            if player is None:
                player = await asyncio.create_subprocess_exec(
                    *cmd(["aplay", "-q", "-f", "S16_LE", "-r", str(m.get("rate", 24000)), "-c", "1", "-t", "raw"], os.environ.get("NUCK_PLAY_DEV")),
                    stdin=asyncio.subprocess.PIPE)
            state["agent_speaking"] = True
            player.stdin.write(base64.b64decode(m["pcm"])); await player.stdin.drain()
            if m.get("last"):
                player.stdin.close(); await player.wait(); player = None
                state["agent_speaking"] = False
        elif t == "call_state" and m.get("state") == "hangup":
            if player:
                player.kill(); player = None
            state["agent_speaking"] = False

async def ping_loop(ws):
    while True:
        await asyncio.sleep(PING_SEC)
        await ws.send(json.dumps({"type": "ping"}))

async def main():
    import websockets
    while True:
        try:
            async with websockets.connect(PHONE) as ws:
                await ws.send(json.dumps({"type": "hello", "token": TOKEN}))
                state = {"agent_speaking": False}
                await asyncio.gather(capture_loop(ws, state), play_loop(ws, state), ping_loop(ws))
        except Exception as e:  # sambung ulang; HP otomatis fallback ke Jalur A saat jembatan mati
            print("terputus:", e); await asyncio.sleep(3)

if __name__ == "__main__":
    asyncio.run(main())
