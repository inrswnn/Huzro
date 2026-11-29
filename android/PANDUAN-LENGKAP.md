# Nuckelavee v0.3.1 — Panduan Konfigurasi Lengkap

Ikuti **berurutan dari atas**. Setiap nomor = satu tindakan. Bagian ⭐ wajib; bagian (opsional) boubah belakangan.
Target: HP Android 13+ tanpa root. Yang jadi "otak" dan selalu-nyala sebaiknya HP khusus (mis. itel kamu).

Daftar isi:
- FASE 1 ⭐ Pasang APK
- FASE 2 ⭐ Alur awal (bahasa, izin, nama, lisensi)
- FASE 3 ⭐ Aktifkan lisensi (khusus kamu, kreator)
- FASE 4 ⭐ Aksesibilitas anti-mati + Shizuku
- FASE 5 ⭐ Otak AI (pilih provider)
- FASE 6 ⭐ Selalu-nyala (baterai & autostart)
- FASE 7 (opsional) Suara & wake word
- FASE 8 (opsional) Digital twin: rekam & belajar
- FASE 9 (opsional) Tool perangkat, approval rate, jadwal
- FASE 10 (opsional) Telegram
- FASE 11 (opsional) Server VPS + dashboard + knowledge base
- FASE 12 ⭐ Uji pertama
- Tile Quick Settings & overlay
- Masalah umum

---

## FASE 1 ⭐ Pasang APK

1. Pindahkan `Nuckelavee-v0.3.1.apk` ke HP (mis. folder Download).
2. Ketuk file APK-nya.
3. Bila muncul "demi keamanan, HP tidak mengizinkan pasang dari sumber ini" → ketuk **Setelan** → nyalakan **Izinkan dari sumber ini** → kembali.
4. Bila **Play Protect** memperingatkan → ketuk **Tetap pasang** (atau **Lainnya → Tetap pasang**).
5. Tunggu sampai **Terpasang**. (Kalau sebelumnya ada v0.1/0.2, ini otomatis menimpa — tanda tangannya sama.)
6. Jangan dibuka dulu dari situ; buka dari ikon Nuckelavee di layar utama.

---

## FASE 2 ⭐ Alur awal (muncul sekali di awal)

Begitu dibuka pertama kali, muncul 4 langkah. Bar di atas menunjukkan progres.

**Langkah A — Bahasa**
1. Pilih bahasa (English, Indonesia, 中文, ไทย, Русский, Español, Français, हिन्दी). Tandanya ✓.
2. Ketuk **Lanjut**.

**Langkah B — Izin** (ketuk tombol di tiap baris; titik jadi terang/✓ kalau sudah)
1. **Notifikasi** → Izinkan.
2. **Tampil di atas aplikasi lain** → geser sakelar Nuckelavee ke ON → tombol Kembali.
3. **Layanan aksesibilitas** → ketuk Buka → pilih **Nuckelavee** → nyalakan → (bila ada "Izinkan setelan terbatas", buka Info aplikasi → ⋮ → **Izinkan setelan terbatas** dulu) → Kembali.
4. **Akses notifikasi** → ketuk Buka → nyalakan **Nuckelavee** → Kembali. (Ini yang bikin agen bisa baca & **balas chat langsung dari notifikasi**.)
5. **Telepon, SMS & kontak** → Izinkan semua.
6. **Kalender** → Izinkan.
7. **Lokasi** → pilih **Saat memakai aplikasi** (untuk 24/7, nanti ubah ke **Izinkan sepanjang waktu** di Setelan HP).
8. **Mikrofon** → Izinkan (untuk perintah suara; boleh dilewati).
9. **Kamera** → Izinkan (boleh dilewati).
10. **Abaikan optimasi baterai** → Izinkan (penting untuk selalu-nyala).
11. Ketuk **Lanjut**. (Izin yang terlewat bisa diberikan nanti; fitur terkait mati sampai diberikan.)

**Langkah C — Nama**
1. Isi nama panggilanmu → **Lanjut**.

**Langkah D — Syarat & Lisensi**
1. Baca ringkas S&K (lisensi, larangan matai/ilegal, larangan dekompilasi).
2. Lanjut ke **FASE 3** untuk mengaktifkan lisensi, lalu kembali ke sini.
3. Centang **"Saya telah membaca dan menyetujui…"**.
4. Ketuk **Setuju & lanjut**. (Tombol baru aktif setelah lisensi aktif + centang.)

---

## FASE 3 ⭐ Aktifkan lisensi (hanya kamu, kreator, yang bisa menerbitkan)

Masih di Langkah D (layar Lisensi):
1. Lihat **ID Perangkat** (format `XXXX-XXXX-XXXX`). Ketuk **Salin**.
2. Buka file **`license-generator.html`** (dari `Nuckelavee-KREATOR-lisensi.zip`) di browser Chrome HP — tidak perlu internet.
3. Tempel ID perangkat → ketuk **Terbitkan kunci** → **Salin kunci**.
4. Kembali ke Nuckelavee → tempel ke kolom **Kunci lisensi** → ketuk **Aktifkan**. Muncul **Lisensi aktif**.
5. (Alternatif via komputer/Termux: `python nuck-license.py XXXX-XXXX-XXXX`.)

> Kunci terikat 1 HP (tak bisa digandakan). Simpan `Nuckelavee-KREATOR-lisensi.zip` baik-baik — isinya kunci privatmu, jangan dibagikan. Untuk memberi lisensi ke HP lain, ulangi dengan ID perangkat HP itu.

---

## FASE 4 ⭐ Aksesibilitas anti-mati + Shizuku

Tanpa ini, HP (apalagi itel) sering mematikan layanan aksesibilitas, dan agen berhenti. Shizuku (hak ADB tanpa root, tanpa PC) membuat Nuckelavee bisa menyalakannya lagi sendiri — dan jadi eksekutor cadangan.

Buka **Agen tidak perlu; ini di Setelan → Kontrol → Shizuku / ADB nirkabel**. Panduan rinci ada di `SETUP_SHIZUKU.md`, ringkasnya:
1. Ketuk **Pasang Shizuku** → pasang dari Play Store → buka sekali, izinkan notifikasinya.
2. Nyalakan **Opsi pengembang**: Setelan HP → Tentang ponsel → ketuk **Nomor versi** 7×.
3. Setelan → Sistem → Opsi pengembang → nyalakan **Wireless debugging**.
4. Di Shizuku ketuk **Pairing** (muncul notifikasi) → di Wireless debugging ketuk **Pair device with pairing code** → tarik notifikasi Shizuku **Enter pairing code** → ketik 6 angka → kirim.
5. Di Shizuku ketuk **Start** → sampai **Shizuku is running**.
6. Kembali ke Nuckelavee → **Minta izin** → Izinkan selalu.
7. Ketuk **Pasang aksesibilitas anti-mati** → muncul **Berhasil ✓**.

> Setelah HP restart, buka Shizuku → **Start** lagi (pairing tak perlu diulang), atau nyalakan **Start on boot** di Shizuku bila tersedia.

---

## FASE 5 ⭐ Otak AI (pilih minimal satu)

Buka tab **Agen** → gulir ke **Otak AI**. Pilih salah satu jalur (boleh lebih dari satu; yang ★ Utama dicoba dulu, sisanya cadangan).

**Jalur API cloud (paling gampang & pintar):**
1. Ketuk **Tambah** → pilih penyedia (Claude / OpenAI / Gemini / Qwen / OpenRouter / Groq / DeepSeek / xAI / Mistral).
2. Tempel **API key** penyedia itu.
3. (Opsional) ganti nama model bila perlu.
4. Ketuk **Tes** → harus **OK**. Jadikan **★ Utama**.

**Jalur gratis di HP (Ollama/Termux)** — lihat `SETUP_OLLAMA.md`. Ringkas: pasang Termux → `pkg install ollama` → `OLLAMA_CONTEXT_LENGTH=8192 ollama serve &` → `ollama pull qwen2.5:3b` → di app tambah **Ollama di HP** (`http://127.0.0.1:11434/v1`, model `qwen2.5:3b`) → **Tes**.

**Jalur VPS** — lihat FASE 11.

> Untuk melihat layar berbasis gambar (bukan hanya struktur/teks), nyalakan sakelar **vision** pada otak AI yang mendukung gambar.

---

## FASE 6 ⭐ Selalu-nyala (biar jalan 24/7)

Setelan → **Kontrol**:
1. Nyalakan **Layanan selalu aktif**.
2. Nyalakan **Jalan otomatis saat HP menyala** (autostart).
3. (Opsional) **Layar selalu nyala** bila ingin agen bekerja dengan layar hidup.

Di HP (penting untuk itel/Infinix/Tecno):
4. **Phone Master / Pengelola HP** → matikan pembersihan otomatis → **Auto-start**: izinkan **Nuckelavee** (dan **Shizuku**, **Termux** bila dipakai).
5. Setelan HP → Aplikasi → Nuckelavee → **Baterai** → **Tidak dibatasi**.
6. Kunci layar sebaiknya **Geser**/**Tidak ada** supaya agen bisa bekerja saat layar mati.

---

## FASE 7 (opsional) Suara & wake word

1. Perintah suara cepat: di **Beranda** atau di **overlay** (orb mengambang), ketuk ikon **mikrofon**, lalu bicara.
2. Pengaturan model suara (STT/TTS) dan kloning suara ada di Setelan → **Suara** (butuh Voice Server sendiri; lihat `voice-server/README.md`). Bagian ini paling eksperimental.

---

## FASE 8 (opsional) Digital twin: rekam & belajar

Tab **Memori**:
1. Nyalakan **Rekam** untuk mulai mencatat kebiasaan (app dibuka, ketukan, teks, notifikasi, tangkapan layar berkala). Sandi/OTP/aplikasi bank **tidak pernah** direkam.
2. Pilih apa saja yang direkam (Setelan → Memori).
3. Pilih **tempat belajar** (HP / VPS / API) — masing-masing ada kelebihan/kekurangannya di layar.
4. Ketuk **Pelajari** untuk membuat ringkasan kebiasaan/rutinitas/gaya bahasa dari log. Rutinitas yang terdeteksi bisa dijalankan otomatis.

---

## FASE 9 (opsional) Tool perangkat, approval rate, jadwal

**Tool perangkat** — tab **Agen → Tool perangkat**: matikan tool yang tak kamu inginkan (telepon, SMS, kontak, kalender, lokasi, web, berkas, setelan, shell, dll). Tool bertanda ⚠ butuh izin/Shizuku/akses notifikasi dulu.

**Mode otonomi** — tab **Agen**: Auto / Semi-auto / Izin. Semi-auto = aksi penting minta izin dan izinmu dipelajari.

**Approval rate & uang** — Setelan → **Batasan**:
1. **Auto-approve dari kebiasaan** (default nyala), **Ambang** 90%, **Minimal contoh** 10.
2. **Batas uang per aksi** Rp500.000, **per hari** Rp2.000.000 (ubah sesukamu).
3. **Wajib sidik jari/PIN untuk aksi uang** — nyalakan bila ingin tiap aksi uang diverifikasi (tidak bisa auto-approve).
4. **Aplikasi terlarang bagi otomasi** (mis. `com.bank.app`) dan zona batasan juga di sini.

**Jadwal lokal** — bisa lewat perintah ("ingatkan 30 menit lagi…", "tiap jam 8 buka IG dan…") atau tool `schedule.add`.

---

## FASE 10 (opsional) Telegram

Setelan → **Kontrol → Telegram**:
1. Buat bot di @BotFather → salin token.
2. Tempel **Token bot** → **Simpan**.
3. Pilih bot dijalankan di **PHONE** (dari HP) / **VPS** / **Hybrid**.
4. Kirim **/start** ke bot → Chat ID pemilik terisi otomatis.
5. Perintah: `/task`, `/status`, `/screenshot`, `/stop`, `/pause`, `/resume`, `/rekam`, `/pelajari`, `/autopilot`, `/skills`, `/antrean`.

> Satu token bot jangan dipakai di HP & VPS sekaligus. Kalau bot sudah di VPS, pilih mode **VPS**.

---

## FASE 11 (opsional) Server VPS + dashboard + knowledge base

Lihat `SETUP_VPS.md` (lengkap). Ringkas:
1. Di VPS: pasang Docker → `cp .env.example .env` → isi `NUCK_TOKEN` (`openssl rand -hex 24`).
2. Jalankan: `docker compose up -d --build` (atau `--profile cpu`/`--profile gpu` untuk Ollama di server).
3. Buka **port 8787**. Dashboard: `http://IP-VPS:8787` (masukkan token).
4. Di app: Setelan → Kontrol → **Server VPS** → isi `http://IP-VPS:8787` + token → **Tes** → **Sambungkan ke VPS**.
5. Otak AI di VPS: tab **Agen → Otak AI → Tambah → Server VPS-ku** (`http://IP-VPS:8787/v1`, kunci = token, model `auto`).
6. (Opsional) nyalakan **Kirim log aktivitas ke VPS** dan **Pakai knowledge base CS dari VPS**; unggah info produk/harga di dashboard → Knowledge Base.

---

## FASE 12 ⭐ Uji pertama

1. Tab **Beranda** → ketik perintah sederhana: **"buka WhatsApp"** → **Jalankan**. Harusnya WA terbuka.
2. Coba tool: **"saya di mana sekarang?"** (pakai lokasi) atau **"SMS terakhir apa?"**.
3. Coba aksi yang butuh izin: **"telepon 08xxxx"** → muncul permintaan izin (di app, notifikasi, dan overlay). Setujui/Tolak.
4. Coba balas chat: saat ada chat masuk, minta **"balas chat X: ..."** → bila lewat notifikasi, agen membalas tanpa buka app.

---

## Tile Quick Settings & overlay
- Tarik panel Quick Settings → **Edit** → tambahkan tile **Nuckelavee** untuk tampil/sembunyi orb atau **STOP darurat** saat agen bekerja.
- Orb mengambang: seret untuk pindah (menempel ke tepi), ketuk untuk panel (perintah, mic, jawab pertanyaan, Pause/Stop/Ambil alih).

## Masalah umum
| Gejala | Solusi |
|---|---|
| Tombol "Setuju & lanjut" mati di awal | Lisensi belum aktif atau centang S&K belum dicentang (FASE 3) |
| "Kunci lisensi tidak sah" | ID perangkat di generator beda dengan yang di app; salin ulang persis |
| Aksesibilitas mati sendiri | Pasang anti-mati (FASE 4); pastikan Shizuku running |
| Agen berhenti saat layar mati / HP idle | FASE 6 (baterai tak dibatasi + autostart + Phone Master) |
| "Otak AI tidak bisa dihubungi" | API key salah/kuota habis, atau Ollama/VPS belum jalan |
| Agen lambat | Pakai otak AI cloud sebagai ★ Utama; model HP memang lambat |
| Tool ber-⚠ tidak jalan | Beri izin terkait / nyalakan Shizuku / aktifkan akses notifikasi |

---
⚠️ **Catatan jujur:** v0.3.1 sudah ter-build & lulus tes internal, tapi **belum diuji di HP nyata**. Kalau ada layar yang error/aneh, kirim screenshot — nanti kuperbaiki.
