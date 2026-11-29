# Otak AI lokal dengan Ollama — di HP (Termux) atau di VPS

Ollama menjalankan model AI di perangkatmu sendiri: tanpa biaya API dan datanya tidak keluar ke penyedia cloud.
Gantinya: lebih lambat dan kurang pintar dibanding model cloud besar. Nuckelavee bisa memakai **beberapa otak sekaligus**
(tab **Model AI**): misalnya API cloud sebagai utama dan Ollama sebagai cadangan, atau sebaliknya.

---

## A. Ollama di HP (Termux)

**Cocok untuk:** HP RAM 8 GB ke atas, tugas teks ringan. Model visi di HP tidak disarankan (sangat lambat).

### Langkah
1. Pasang **Termux** dari F-Droid atau rilis GitHub resmi Termux.
2. Di Termux:
   ```
   pkg update && pkg install ollama
   ```
3. Jalankan server Ollama dengan konteks 8192 (prompt agen panjang; konteks bawaan terlalu kecil):
   ```
   termux-wake-lock
   OLLAMA_CONTEXT_LENGTH=8192 ollama serve &
   ```
4. Unduh model:
   ```
   ollama pull qwen2.5:3b
   ```
5. App Nuckelavee → tab **Model AI** → tambah **Ollama di HP (Termux)** → alamat `http://127.0.0.1:11434/v1`,
   model `qwen2.5:3b` → **Tes**.

Biarkan sesi Termux tetap terbuka di latar (jangan ketik `exit`). Di **Phone Master** (itel/Infinix/Tecno) izinkan Termux di
*Auto-start* dan matikan pembersihan otomatis; di Setelan → Aplikasi → Termux → Baterai pilih *Tidak dibatasi*.

### Unduhan gagal?
Bila `pkg install` atau `ollama pull` macet/error di WiFi (beberapa ISP memblokir server unduhan), pindah ke **data seluler (4G)**
atau nyalakan **1.1.1.1 / WARP** sebentar, lalu ulangi perintahnya. Unduhan yang terputus akan dilanjutkan.

### Pilihan model di HP
| Model | Ukuran | Catatan |
|---|---|---|
| `qwen2.5:1.5b` | ±1 GB | Paling cepat, cukup untuk perintah sederhana |
| `qwen2.5:3b` | ±1,9 GB | **Disarankan** untuk HP 8 GB |
| `qwen2.5:7b` | ±4,7 GB | Lebih pintar tapi lambat; bisa ditutup paksa sistem bila RAM penuh |

### Opsional: jalan otomatis setelah HP restart
Pasang add-on **Termux:Boot** (sumber yang sama dengan Termux), buka sekali, lalu di Termux:
```
mkdir -p ~/.termux/boot
printf '#!/data/data/com.termux/files/usr/bin/sh\ntermux-wake-lock\nOLLAMA_CONTEXT_LENGTH=8192 ollama serve\n' > ~/.termux/boot/ollama.sh
chmod +x ~/.termux/boot/ollama.sh
```

---

## B. Ollama di VPS (CPU atau GPU)

Pasang server dulu (`SETUP_VPS.md`), lalu jalankan dengan profil `cpu` atau `gpu`. Server memilih model sendiri bila app
memakai model `auto`: **model visi** saat ada screenshot, **model teks** untuk sisanya. Atur keduanya di `.env`:
```
DEFAULT_MODEL=qwen2.5:7b
VISION_MODEL=qwen2.5vl:7b
```
Unduh model yang dipilih (ganti `ollama-cpu` jadi `ollama-gpu` untuk VPS GPU):
```
docker compose exec ollama-cpu ollama pull qwen2.5:7b
docker compose exec ollama-cpu ollama pull qwen2.5vl:7b
docker compose up -d
```

### Pilihan model per jenis VPS
| VPS | Model teks (`DEFAULT_MODEL`) | Model visi (`VISION_MODEL`) | Catatan |
|---|---|---|---|
| CPU 4 vCPU / 8 GB | `qwen2.5:3b` | `qwen2.5vl:3b` | Visi lambat (puluhan detik per screenshot) |
| CPU 8 vCPU / 16 GB | `qwen2.5:7b` | `qwen2.5vl:7b` | Teks lumayan; visi tetap lambat |
| GPU 12–16 GB VRAM | `qwen2.5:7b` atau `qwen2.5:14b` | `qwen2.5vl:7b` atau `qwen3-vl:8b` | Nyaman untuk agen layar |
| GPU 24 GB+ VRAM | `qwen2.5:14b` / `qwen2.5:32b` | `qwen3-vl:8b` | Cepat dan lebih teliti |

Pegangan kasar: RAM/VRAM yang dibutuhkan ≈ ukuran file model + 1–2 GB untuk konteks. Bila pakai dua model sekaligus (teks + visi),
jumlahkan keduanya, atau pakai satu model visi untuk keduanya (isi `DEFAULT_MODEL` dan `VISION_MODEL` dengan model yang sama).

**Model yang lebih baru:** `qwen3-vl` (2b/4b/8b/30b/32b) dibuat khusus juga untuk mengoperasikan antarmuka HP/komputer, dan
`qwen3.5` (mis. `qwen3.5:9b`, `qwen3.5:27b`) juga bisa membaca gambar. Keduanya bisa lebih pintar, tapi punya mode "berpikir" yang membuat jawaban
lebih lama. Coba dulu; bila terasa lambat, kembali ke `qwen2.5`/`qwen2.5vl`.

### Panjang konteks
Atur di `.env` dengan `OLLAMA_CONTEXT_LENGTH` (kosong = 8192 di profil CPU, 16384 di GPU). Konteks terlalu kecil membuat
prompt agen terpotong dan keputusannya kacau; terlalu besar memakan RAM/VRAM.

### Knowledge base lebih pintar (opsional)
Pencarian KB bawaan memakai kata kunci. Untuk pencarian makna:
```
docker compose exec ollama-cpu ollama pull nomic-embed-text
```
Isi `EMBED_MODEL=nomic-embed-text` di `.env` → `docker compose up -d` → unggah ulang dokumen KB.

---

## C. Tanpa Ollama: server meneruskan ke API
Bila VPS-mu kecil tapi kamu ingin kunci API tidak disimpan di HP: di `.env` isi
```
BRAIN_MODE=upstream
UPSTREAM_URL=https://openrouter.ai/api/v1
UPSTREAM_KEY=kunci-api-kamu
UPSTREAM_MODEL=nama-model
```
Semua penyedia yang kompatibel OpenAI bisa dipakai. HP tetap memakai **Server VPS-ku** dengan model `auto`.
