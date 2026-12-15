# Dhev Island – Dynamic Island untuk Android (Redmi Pad 2 Pro)

Island hitam di tengah atas layar yang mengembang dengan animasi spring (kenyal, ada overshoot tipis, ikut refresh rate 120 Hz).

**Yang ditampilkan (semua aplikasi)**
- Chat (WhatsApp, Telegram, IG, dll): foto pengirim + ikon aplikasi, pesan terakhir, tombol aksi, **balas langsung**
- Panggilan masuk (tombol Jawab/Tolak dari aplikasinya) & panggilan berjalan dengan durasi
- Timer, stopwatch, perekam layar/suara (live di island)
- Unduhan / upload / instalasi dengan progres
- Musik & video dengan progress bar, ketuk bar untuk lompat
- Mode dering/getar/senyap, headset & earbuds Bluetooth, charging, baterai lemah
- Lebar saat terbuka mengikuti layar: persen berbeda untuk potret & lanskap, berubah halus saat tablet diputar
- Pilih aplikasi yang boleh tampil, sembunyikan isi pesan, notifikasi senyap on/off

**Versi awal**
- Notifikasi masuk (ikon aplikasi + judul + isi), tap untuk buka aplikasinya, swipe ke atas untuk tutup
- Musik (Spotify, YT Music, dll): mode compact + equalizer, expand saat lagu ganti atau ditap, ada tombol prev / play-pause / next
- Charging: muncul saat charger dicolok, dengan bar persen baterai
- Pengaturan: posisi dari atas, lebar & tinggi pill, pill saat idle on/off

## Build APK lewat GitHub Actions

1. Buat repo baru di GitHub, lalu upload / push seluruh isi folder ini ke branch `main`
2. Buka tab **Actions** → workflow **Build APK** jalan otomatis (atau klik *Run workflow*)
3. Setelah hijau, buka run-nya → bagian **Artifacts** → unduh `DhevIsland-debug-apk` → ekstrak → `app-debug.apk`
4. Pindahkan APK ke tablet dan install

Atau buka folder ini di Android Studio lalu Run.

## Setup di tablet

1. **Mode terbaik (Aksesibilitas):** Pengaturan → Aksesibilitas → Dhev Island → ON.
   Kalau tidak bisa dinyalakan (APK di luar Play Store): Info aplikasi → ⋮ → **Izinkan setelan terbatas**, lalu coba lagi.
   Di mode ini island tampil di atas status bar, bisa ditap, dan window-nya tidak pernah di-resize (tidak ada patah di awal animasi).
2. Izinkan **akses notifikasi** (untuk notif & musik).
3. Tekan **Tes notifikasi / Tes musik / Tes charging**. Nyalakan **Tampilkan FPS** untuk melihat fps tiap animasi lewat toast.

Mode cadangan (izin overlay) tetap ada, tapi di mode itu island berada di bawah status bar, jadi tap di area status bar bisa ditangkap sistem.

Khusus HyperOS:
- Pengaturan → Layar → **Kecepatan refresh: 120 Hz / Kustom** (mode Dinamis bisa menurunkan refresh rate)
- Info aplikasi → Mulai otomatis: ON, Hemat baterai: **Tanpa batasan**

## Kenapa animasinya mulus

- Gerakan dihitung per vsync (Choreographer), jadi ikut refresh rate layar, tidak pakai timer
- Saat animasi, aplikasi minta layar ke refresh rate tertinggi, lalu dilepas lagi 1,2 detik setelah selesai (hemat baterai)
- Tiap frame ringan: tanpa clipPath, ikon sudah jadi bitmap, teks di-layout sekali
- Konten expanded ikut membesar bersama bentuk island (skala 0.88 → 1, fade di paruh kedua gerakan) dan tidak pernah keluar dari bentuknya

## Struktur kode

| File | Fungsi |
|---|---|
| `Spring.kt` | Fisika spring (sub-step 1/240 dtk, stabil di semua refresh rate) |
| `IslandView.kt` | View island: menggambar, animasi, sentuhan |
| `IslandOverlay.kt` | Window overlay + logika state (notif / musik / charging) |
| `IslandA11y.kt` | Host terbaik (overlay aksesibilitas) |
| `IslandService.kt` | Host cadangan (izin overlay) |
| `IslandListener.kt` | Baca notifikasi & sesi media |
| `MainActivity.kt` | Layar izin & pengaturan |
| `preview/index.html` | Preview animasi di browser dengan rumus spring yang sama |

## Atur rasa animasi

Di `IslandView.kt`: `Spring(0f, 420f, 30f, ...)` untuk lebar/tinggi.
- Naikkan kedua angka (mis. 520 / 34) → lebih cepat dan tegas
- Turunkan angka kedua (mis. 24) → lebih kenyal / goyang
- Angka kedua mendekati `2 × √kekakuan` (≈ 41 untuk 420) → tanpa overshoot

## Download APK langsung

https://github.com/dhevvlibra/dhevvisland/releases/latest/download/DhevIsland.apk

Selalu mengarah ke build terbaru. Update baru bisa langsung di-install menimpa versi lama.
