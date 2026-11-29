# NUCKELAVEE — Android (v0.2.0)

Agen otonom yang mengoperasikan HP Android seperti manusia, plus **kembaran digital (User 2.0)** yang belajar dari cara kamu
memakai HP. Bisa jalan **sepenuhnya di HP**, **sepenuhnya lewat server VPS**, atau **campuran (hybrid)**.

Alur kerja: **Understand → Contextualize → Plan → Assess → Govern → Act → Observe → Verify → Learn**.
Aksi yang dicoba ≠ aksi yang selesai; hanya bukti terverifikasi yang dihitung.

## Status jujur
- APK v0.2.0 **ter-compile** (minimal Android 13), 95 tes inti (`core`) dan 18 tes server lulus.
- **Belum dicoba di HP nyata untuk versi ini.** Harapkan penyesuaian per merek/ROM (terutama itel/Infinix/Tecno yang agresif mematikan aplikasi latar).
- Server: dites dengan pytest dan dijalankan langsung (uvicorn) + dashboard dicek di browser. Image Docker-nya belum di-build di
  lingkungan penyusun (Docker Hub terblokir di sana); `docker-compose.yml` sudah divalidasi.

## Fitur
**Agen layar**
- Melihat layar bertingkat: struktur UI aksesibilitas → OCR di HP → model visi (hanya bila perlu).
- Eksekutor: layanan aksesibilitas (gestur, ketik, screenshot), cadangan **Shizuku** (perintah `input`/`screencap` level ADB).
- Setiap aksi lewat PolicyEngine: mode Auto / Semi-auto / Izin + zona Batasan. Tombol "Kirim/Bayar/Hapus" otomatis minta persetujuan.
- Jalur cepat tanpa AI untuk perintah sederhana ("buka WA", home, back) dan **Skill** (urutan langkah pasti: `kirim_wa`, `cek_chat`, `cek_ip`).

**Otak AI pilihan** (tab *Model AI*) — Claude, OpenAI, Gemini, Qwen, OpenRouter, Groq, DeepSeek, xAI, Mistral, Ollama di HP (Termux),
**Server VPS-ku**, atau Custom (OpenAI-compatible). Beberapa bisa aktif sekaligus; bila satu gagal, otomatis pindah ke berikutnya.

**Kembaran digital (tab *Twin*)**
- **Rekam**: aplikasi yang dibuka, ketukan, teks yang diketik, notifikasi, screenshot berkala (OCR). Disimpan terenkripsi
  AES-256-GCM (kunci di Android Keystore), retensi selamanya, bisa dilihat/cari/hapus/ekspor di tab *Log*.
- **Tidak pernah direkam**: kolom sandi, teks berisi OTP/PIN, aplikasi bank, keyboard, dan Nuckelavee sendiri.
- **Belajar** (pilih tempat: HP / VPS / API, masing-masing ada kelebihan & kekurangannya di app): rutinitas, prosedur, gaya bahasa,
  preferensi, dan kebiasaan menyetujui. Tugas yang dikerjakan agen juga dicatat sebagai kebiasaan.
- **Approval rate**: setiap jawaban Setuju/Tolak dipelajari per jenis aksi. Bila aksi uang tidak dijawab dalam **2 menit** dan
  approval rate-nya **≥ 90%**, agen menyetujui sendiri. Pengaman bawaan (bisa diubah di Setelan): minimal 10 data, maks Rp500.000
  per aksi, Rp2.000.000 per hari, penerima harus sudah dikenal. Perintah yang berasal dari isi luar (mis. chat masuk) **tidak pernah**
  disetujui otomatis untuk uang.
- **Rutinitas** yang terdeteksi bisa dijalankan otomatis; **Autopilot** (opsional) membalas chat dengan gaya bahasamu saat HP menganggur.

**Selalu menyala** — layanan latar depan + wake lock + WiFi lock, watchdog, mulai saat boot, dan aksesibilitas yang menyala lagi sendiri
(lewat Shizuku, lihat `SETUP_SHIZUKU.md`).

**Kontrol jarak jauh** — bot Telegram (di HP, di VPS, atau Hybrid) dan dashboard web di VPS.

**Tampilan** — monokrom (hitam/abu/putih) dengan kaca *liquid glass*; maskot kuda wireframe di overlay dengan ekspresi
(diam, berpikir, bekerja, menunggu izin, berhasil, gagal) dan panel kaca: Setuju/Tolak, Pause, Ambil alih, Stop, Rekam.

## Arsitektur hybrid
| Bagian | Di HP | Di VPS (opsional) |
|---|---|---|
| Otak AI | API cloud pilihanmu / Ollama di Termux | Ollama CPU atau GPU, atau diteruskan ke API (kunci cukup di server) |
| Telegram + jadwal + antrean | Bot dari HP | Bot di server; jadwal tetap jalan; tugas mengantre saat HP offline |
| Knowledge base CS | — | Unggah info produk/harga/FAQ (txt, md, csv, pdf); dipakai saat membalas pelanggan |
| Dashboard & log | Tab Log di app | Dashboard web: status HP, screenshot, tugas, jadwal, log, izin, analitik |

HP yang membuka koneksi keluar ke VPS (WebSocket), jadi HP tidak butuh IP publik/port forwarding. **Bila VPS mati, HP tetap bekerja
sendiri.** Setiap bagian bisa dipindah satu per satu.

## Perintah Telegram
Dari HP: `/task <perintah>` (atau kirim teks biasa) · `/status` · `/screenshot` · `/stop` · `/pause` · `/resume` · `/logs` · `/rekam on|off`
· `/pelajari` · `/rutinitas` · `/approval` · `/autopilot on|off` · `/skills` · `/skill <nama> <input>` · `/antrean`

Dari VPS: `/task` · `/status` · `/stop` · `/pause` · `/resume` · `/screenshot` · `/rekam` · `/pelajari` · `/autopilot` · `/jadwal` · `/logs`

## Struktur
- `core/` — Kotlin murni + 95 tes: Intent Engine, PolicyEngine, Orchestrator, Evidence Ledger, Model Router, ScreenAgentLoop,
  kembaran digital (`Twin.kt`: PrivacyGuard, ApprovalLearner, TwinLearner).
- `app/` — aplikasi Android (Compose): tab Beranda / Twin / Log / Model AI / Setelan, overlay maskot, layanan aksesibilitas,
  layanan selalu-aktif, Telegram, jembatan VPS, Shizuku, perekam & pembelajar twin.
- `server/` — server VPS (FastAPI + SQLite): hub HP, Telegram, jadwal & antrean, knowledge base, dashboard, gateway otak AI.
- `bridge/`, `voice-server/` — kerangka jembatan suara & kloning suara dari versi awal (⚠ belum diuji).

## Panduan
- `SETUP_VPS.md` — pasang server VPS (CPU/GPU), dashboard, sambungkan HP.
- `SETUP_SHIZUKU.md` — Shizuku lewat Wireless debugging (tanpa PC, tanpa split screen) + aksesibilitas anti-mati.
- `SETUP_OLLAMA.md` — model lokal di HP (Termux) atau di VPS, pilihan model CPU vs GPU.

## Build
```
./gradlew :core:test                 # tes inti
./gradlew :app:assembleRelease       # app/build/outputs/apk/release/app-release.apk
cd server && pip install -r requirements-dev.txt && pytest
```
JDK 17+ dan Android SDK 35. APK ditandatangani dengan `keystore/nuckelavee.jks` (kunci pribadi untuk sideload; versi baru bisa dipasang
menimpa versi lama). Ganti keystore & kata sandinya bila repo ini dibagikan ke orang lain.

## Privasi & keamanan
- Kunci API disimpan di penyimpanan privat aplikasi. Log twin di HP terenkripsi.
- Bila "Kirim log aktivitas ke VPS" dinyalakan, salinan log disimpan **tanpa enkripsi** di database server.
  Pakai HTTPS (profil `tls`) dan amankan akses VPS-mu.
- Teks layar/screenshot yang dikirim untuk keputusan atau belajar pergi ke model yang kamu pilih (cloud bila itu yang dipakai).
- Mode **Auto** bisa mengirim pesan tanpa bertanya; pakai Semi-auto/Izin atau zona Batasan bila ingin selalu ditanya.

## Keterbatasan
- Banyak aplikasi bank memblokir aksesibilitas — tidak akan terbaca/terkendali (dan memang dikecualikan dari rekaman).
- Shizuku tanpa root perlu dinyalakan lagi setelah HP restart (izin anti-mati yang sudah diberikan tetap tersimpan).
- Mengangkat panggilan & suara dua arah (Jalur B) sangat bergantung ROM; bila gagal, alur turun ke SMS (Jalur A).
- Ditujukan untuk sideload pribadi, bukan Google Play.
