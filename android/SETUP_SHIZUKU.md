# Shizuku / ADB nirkabel (tanpa PC, tanpa split screen)

**Gunanya untuk Nuckelavee:**
1. **Aksesibilitas anti-mati** — sistem HP (terutama itel/Infinix/Tecno) sering mematikan layanan aksesibilitas. Dengan izin dari
   Shizuku, Nuckelavee menyalakannya lagi sendiri dalam beberapa detik.
2. **Eksekutor cadangan** — bila aksesibilitas sedang mati, agen tetap bisa mengetuk, menggeser, mengetik, membuka aplikasi,
   dan mengambil screenshot lewat perintah level ADB.

Butuh: Android 11+ (Nuckelavee sendiri minimal Android 13) dan **WiFi** (Wireless debugging hanya jalan di WiFi; boleh WiFi
tanpa internet, mis. hotspot HP lain).

---

## Langkah 1 — Pasang Shizuku
App Nuckelavee → **Setelan → Kontrol → Shizuku / ADB nirkabel** → tekan **Pasang Shizuku** (membuka Play Store).
Setelah terpasang, buka Shizuku sekali dan **izinkan notifikasi** (wajib untuk pairing).

## Langkah 2 — Nyalakan Opsi pengembang
**Setelan HP → Tentang ponsel** → ketuk **Nomor versi** (*Build number*) 7 kali sampai muncul "Anda sekarang pengembang".
(Di itel bisa juga di *Setelan → Tentang ponsel → Versi*.)

## Langkah 3 — Nyalakan Wireless debugging
**Setelan → Sistem → Opsi pengembang** → nyalakan **Wireless debugging** (*Debugging nirkabel*) → **Izinkan** untuk jaringan WiFi ini.

## Langkah 4 — Pairing lewat notifikasi
1. Buka **Shizuku** → di bagian *Start via Wireless debugging* tekan **Pairing**. Shizuku memasang notifikasi "Pairing".
2. Kembali ke **Opsi pengembang → Wireless debugging** → tekan **Pair device with pairing code**. Muncul **kode 6 angka**.
3. **Tarik turun panel notifikasi** (biarkan kode tetap tampil) → di notifikasi Shizuku tekan **Enter pairing code** → ketik
   6 angka tadi → kirim. Muncul "Pairing berhasil".

Tidak perlu split screen: kode diketik langsung dari panel notifikasi.

## Langkah 5 — Start
Kembali ke Shizuku → tekan **Start** (di *Start via Wireless debugging*). Tunggu sampai tertulis **Shizuku is running**.

## Langkah 6 — Izinkan Nuckelavee
App Nuckelavee → **Setelan → Kontrol → Shizuku / ADB nirkabel**:
1. Tekan **Minta izin** → **Izinkan selalu**.
2. Tekan **Pasang aksesibilitas anti-mati** → harus muncul **Berhasil ✓**.

Izin anti-mati ini **tersimpan permanen** (tetap ada setelah restart dan setelah update APK), dan hanya hilang bila app dicopot.
Jadi walau Shizuku nanti mati, aksesibilitas tetap dinyalakan lagi otomatis.

## Langkah 7 — Supaya Shizuku tidak dibunuh
- **itel/Infinix/Tecno**: buka **Phone Master** → matikan pembersihan otomatis, lalu di *Auto-start* izinkan **Shizuku** dan **Nuckelavee**.
- **Setelan → Aplikasi → Shizuku → Baterai** → *Tidak dibatasi*.

---

## Setelah HP restart
Shizuku tanpa root berhenti setiap HP restart. Pilih salah satu:
- Buka Shizuku → **Start** lagi (pairing tidak perlu diulang; WiFi + Wireless debugging harus nyala).
- Atau di **Setelan Shizuku** nyalakan **Start on boot** bila ada (Shizuku 13.6+ di Android 13+): Shizuku menunggu WiFi lalu
  start sendiri.

Yang tetap jalan tanpa Shizuku: aksesibilitas anti-mati (izinnya permanen). Yang butuh Shizuku hidup: eksekutor cadangan.

## Alternatif: dari PC (sekali saja)
Bila tidak mau pakai Shizuku, sambungkan HP ke PC dengan USB debugging lalu jalankan:
```
adb shell pm grant id.nuckelavee.app android.permission.WRITE_SECURE_SETTINGS
```
Ini memberi aksesibilitas anti-mati yang sama (tanpa eksekutor cadangan).

## Masalah umum
| Gejala | Solusi |
|---|---|
| Notifikasi pairing tidak muncul | Izinkan notifikasi untuk Shizuku (Setelan → Aplikasi → Shizuku → Notifikasi) |
| "Pairing gagal" | Kode kedaluwarsa — tekan *Pair device with pairing code* lagi dan ketik kode baru dengan cepat |
| Wireless debugging mati sendiri | Wajib tersambung WiFi; matikan lalu nyalakan lagi Wireless debugging |
| Tombol **Minta izin** abu-abu | Shizuku belum *running* — ulangi Langkah 5 |
| **Pasang aksesibilitas anti-mati** gagal | Pastikan izin Shizuku untuk Nuckelavee sudah *Izinkan selalu*, lalu coba lagi |
| Aksesibilitas tetap mati | Buka Setelan → Aksesibilitas → Nuckelavee → nyalakan sekali manual; bila diblokir, buka Info aplikasi → ⋮ → *Izinkan setelan terbatas* |

Keamanan: Wireless debugging memberi akses tingkat ADB ke HP. Jangan memasangkan (pairing) perangkat yang tidak kamu kenal, dan
hindari menyalakannya di WiFi publik.
