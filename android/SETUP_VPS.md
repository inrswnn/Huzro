# Pasang Server VPS Nuckelavee

Server VPS itu **opsional**. Tanpa VPS, Nuckelavee tetap jalan penuh di HP. Dengan VPS kamu dapat:
dashboard web, bot Telegram yang tetap hidup walau HP sedang sibuk/offline, jadwal & antrean tugas, knowledge base CS,
cadangan log, dan otak AI di server (CPU atau GPU).

HP yang menyambung **keluar** ke VPS, jadi HP tidak perlu IP publik. Bila VPS mati, HP otomatis lanjut sendiri.

---

## 0. Pilih jenis VPS

| Pilihan | Cocok untuk | Spesifikasi minimal |
|---|---|---|
| **Hanya hub** (otak AI tetap pakai API cloud / HP) | Dashboard, Telegram, jadwal, KB | 1–2 vCPU, 2 GB RAM, Ubuntu 22.04/24.04 |
| **CPU + Ollama** | Otak AI teks sendiri, tanpa biaya API | 4–8 vCPU, 8–16 GB RAM, disk 40 GB |
| **GPU + Ollama** | Otak AI cepat + model visi (baca screenshot) | GPU NVIDIA 12–24 GB VRAM, disk 60 GB |

Catatan jujur: Ollama di CPU **lambat** untuk model visi (bisa puluhan detik per screenshot). Di VPS CPU, biarkan agen memakai
struktur layar (cepat, tanpa gambar) dan pakai GPU atau API cloud kalau sering butuh visi. Rincian model ada di `SETUP_OLLAMA.md`.

---

## 1. Masuk ke VPS lewat SSH
Dari HP bisa pakai **Termux**:
```
pkg install openssh
ssh root@IP-VPS
```
(Ganti `IP-VPS` dengan IP dari penyedia VPS. Masukkan kata sandi root.)

## 2. Pasang Docker
```
curl -fsSL https://get.docker.com | sh
```
Cek: `docker compose version` harus menampilkan versi.

**Khusus VPS GPU:** pastikan driver NVIDIA dan *NVIDIA Container Toolkit* terpasang (banyak penyedia GPU sudah memasangnya).
Cek dengan `nvidia-smi` — harus muncul nama GPU.

## 3. Kirim folder server ke VPS
File `Nuckelavee-server-v0.2.0.zip` ada di HP (folder Download). Di Termux (jendela baru, bukan yang sedang SSH):
```
termux-setup-storage
scp ~/storage/downloads/Nuckelavee-server-v0.2.0.zip root@IP-VPS:/root/
```
Lalu di VPS:
```
apt install -y unzip
cd /root && unzip Nuckelavee-server-v0.2.0.zip && cd server
```

## 4. Isi pengaturan (.env)
```
cp .env.example .env
openssl rand -hex 24
```
Salin hasil `openssl` (token acak). Buka `.env`:
```
nano .env
```
- `NUCK_TOKEN=` → tempel token tadi. **Ini kunci server-mu, jangan dibagikan.**
- `BRAIN_MODE=` → `ollama` (otak AI di VPS ini), `upstream` (server meneruskan ke API, mis. OpenRouter), atau `off`.
- `TELEGRAM_TOKEN=` → isi hanya bila bot mau dijalankan di VPS (lihat langkah 9).

Simpan: `Ctrl+O`, Enter, `Ctrl+X`.

## 5. Jalankan
Pilih **satu** sesuai jenis VPS:
```
docker compose up -d --build                    # hanya hub
docker compose --profile cpu up -d --build      # + Ollama CPU
docker compose --profile gpu up -d --build      # + Ollama GPU
```
Cek: `docker compose ps` → `nuck` berstatus *running/healthy*.

Bila memakai Ollama, unduh modelnya (contoh CPU):
```
docker compose exec ollama-cpu ollama pull qwen2.5:7b
```
(GPU: ganti `ollama-cpu` jadi `ollama-gpu`. Pilihan model: `SETUP_OLLAMA.md`.)

## 6. Buka port
Bila VPS memakai firewall `ufw`: `ufw allow 8787/tcp`. Bila penyedia VPS punya firewall di panel web, buka port **8787 TCP** di sana.

## 7. Buka dashboard
Di browser: `http://IP-VPS:8787` → masukkan token dari langkah 4.

## 8. Sambungkan HP
Di app Nuckelavee: **Setelan → Kontrol → Server VPS (hybrid)**
1. **Alamat server**: `http://IP-VPS:8787`
2. **Token server**: token dari langkah 4
3. Nyalakan **Sambungkan ke VPS** → tekan **Tes** → harus muncul **Terhubung ✓**
4. Opsional: **Kirim log aktivitas ke VPS** (log tampil di dashboard) dan **Pakai knowledge base CS dari VPS**.

**Otak AI di VPS:** tab **Model AI** → tambah **Server VPS-ku** → alamat `http://IP-VPS:8787/v1`, kunci = token server,
model `auto` (server memilih model teks atau visi sendiri) → **Tes**.

## 9. Telegram di VPS (opsional)
1. Isi `TELEGRAM_TOKEN=` di `.env` dengan token dari @BotFather, lalu `docker compose up -d`.
2. Di app: **Setelan → Kontrol → Telegram** → pilih **VPS** (bot hanya di server) atau **Hybrid** (server dulu; HP ambil alih
   bila koneksi ke VPS putus).
3. Kirim `/start` ke bot **segera**. Bila `TELEGRAM_CHAT_ID` kosong, orang pertama yang mengirim `/start` jadi pemilik — jadi
   pastikan itu kamu, atau isi `TELEGRAM_CHAT_ID` dengan ID chat-mu.

Satu token bot tidak boleh dipakai dua tempat sekaligus. Pilih mode **VPS** bila bot sudah jalan di server.

## 10. Knowledge base CS
Dashboard → **Knowledge Base** → unggah daftar harga, info produk, FAQ, kebijakan (txt/md/csv/pdf, maks 20 MB).
Tes di kotak **Uji pencarian**. Di HP nyalakan **Pakai knowledge base CS dari VPS**; agen & Autopilot memakainya saat membalas.

## 11. Jadwal
Dashboard → **Jadwal**: harian (jam + hari), sekali, atau tiap N menit. Tugas dari jadwal dikirim ke HP; bila HP offline,
tugas mengantre dan dikirim saat HP tersambung lagi.

---

## HTTPS (sangat disarankan)
Tanpa HTTPS, token & isi log lewat internet tanpa enkripsi. Butuh domain:
1. Di pengelola domain, buat **A record** (mis. `nuck.domainku.com`) → IP VPS.
2. Di `.env`: `DOMAIN=nuck.domainku.com` dan `NUCK_PORT=127.0.0.1:8787` (port 8787 tidak lagi terbuka ke internet).
3. Jalankan dengan profil `tls` (+ profil Ollama bila dipakai):
   ```
   docker compose --profile tls --profile cpu up -d --build
   ```
4. Buka port 80 & 443. Di app ganti alamat jadi `https://nuck.domainku.com` dan model jadi `https://nuck.domainku.com/v1`.

## Perawatan
- **Lihat log server:** `docker compose logs -f nuck`
- **Perbarui:** ganti isi folder `server` dengan versi baru (file `.env` jangan dihapus) → `docker compose up -d --build`
- **Cadangan:** `docker compose cp nuck:/data ./cadangan-$(date +%F)` (database tugas, jadwal, log, KB).
- **Hentikan:** `docker compose down` — data tetap aman. **Jangan** pakai `down -v` (itu menghapus data & model).

## Privasi
Log yang dikirim dari HP disimpan **tanpa enkripsi** di database server (`/data/nuckelavee.db` di dalam container). Di HP log tetap terenkripsi. Jangan nyalakan
**Kirim log aktivitas ke VPS** bila VPS-mu tidak kamu percaya sepenuhnya.

## Masalah umum
| Gejala | Penyebab & solusi |
|---|---|
| App: "token VPS ditolak" | Token di app beda dengan `NUCK_TOKEN` di `.env` |
| App: "Tidak terhubung" | Port 8787 belum dibuka / alamat salah / server mati (`docker compose ps`) |
| Container `nuck` berhenti terus | `NUCK_TOKEN` kosong atau kurang dari 16 karakter → `docker compose logs nuck` |
| Model AI: "Otak AI tidak bisa dihubungi" | Profil `cpu`/`gpu` belum dijalankan, atau model belum di-`pull` |
| Jawaban AI sangat lambat | Model terlalu besar untuk VPS CPU → pakai model lebih kecil (`SETUP_OLLAMA.md`) |
| Telegram error 409 / bot diam | Token bot dipakai di HP dan VPS sekaligus → app mode **VPS** |
| Dashboard: tombol abu-abu | HP sedang offline; tugas tetap mengantre |
