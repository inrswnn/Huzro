# Nuckelavee Voice Server (kloning suara self-hosted)

Berjalan di PC/server Anda sendiri; sampel suara tidak dikirim ke pihak ketiga dan tidak disimpan di HP.

## Pasang (Python 3.9–3.10 disarankan untuk OpenVoice)
```
pip install -r requirements.txt
pip install git+https://github.com/myshell-ai/OpenVoice.git
pip install piper-tts      # unduh model id_ID-news_tts-medium (.onnx + .json) dan set PIPER_MODEL
# unduh checkpoint OpenVoice v2 (folder converter) dan set OPENVOICE_CKPT
export NUCK_VOICE_TOKEN="isi-token-panjang-acak"
uvicorn server:app --host 0.0.0.0 --port 8800
```
Pasang di balik TLS atau jaringan privat (mis. Tailscale). Di aplikasi: tab Suara → isi URL (mis. `https://pc-anda:8800`) dan token yang sama.

## Cara kerja
- **Enroll**: aplikasi merekam sampel ≥15 dtk + frasa acak yang dibacakan langsung. Server memverifikasi isi frasa (Whisper) dan
  kecocokan penutur (Resemblyzer ≥ 0.75). Gagal → semua data dihapus. Lolos → hanya embedding warna suara yang disimpan.
- **Speak**: teks → Piper (suara dasar Indonesia) → OpenVoice mengubah warna suara ke suara Anda → PCM 24 kHz. Hasil diberi watermark bila `wavmark` ada.
- **Delete**: hapus profil dari server. Log audit hanya mencatat waktu, profil, dan panjang teks.

## Jujur soal batasan
- Kerangka ini belum diuji; nama fungsi OpenVoice/Piper bisa berbeda antar versi.
- XTTS-v2 sengaja tidak dipakai: tidak mendukung bahasa Indonesia dan berlisensi non-komersial. OpenVoice (MIT) mengubah *warna suara* dari
  suara dasar, jadi kualitas logat/prosodi mengikuti suara Piper, bukan sepenuhnya meniru gaya bicara Anda.
- Verifikasi pemilik suara menahan klip curian, tetapi bukan jaminan terhadap lawan yang sudah punya model klon real-time.
- Gunakan hanya untuk suara Anda sendiri. Menirukan orang lain tanpa izin dapat melanggar hukum.
