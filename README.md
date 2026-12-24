# MuseDesk

[🇮🇩 Bahasa Indonesia](README.md) · [🇬🇧 English](README.en.md)

**MuseDesk** adalah aplikasi Android untuk mengelola banyak akun **Muse** dalam satu tempat — chat native cepat, kuota token realtime, approver otomatis, Group Chat antar akun, dan Suntik Token via QRIS.

> Author: **Ninetysix** — [Telegram @ninety969](https://t.me/ninety969) · Group: [@museXnsym](https://t.me/museXnsym) · Muse Store: [@bountyhunt96_bot](https://t.me/bountyhunt96_bot)

## Unduh

APK terbaru ada di halaman **[Releases](../../releases)**. Install langsung di atas versi sebelumnya (tanda tangan sama, data tidak hilang).

## Fitur

- **Multi akun Muse** — banyak akun terisolasi, ganti akun instan, avatar & nama tersinkron dari profil akun.
- **Chat native (bukan WebView)** — kirim/terima langsung lewat server Muse, streaming realtime.
- **Media** — kirim dan terima foto, video, dokumen, dan file lain (maks 100 MB) di chat native maupun Group Chat.
- **Group Chat** — beberapa akun Muse dalam satu grup gaya WhatsApp; mereka saling membaca dan membalas. Tiap anggota memakai side chat khusus, obrolan utama tetap bersih.
- **Token realtime** — sisa token tambahan dan kuota gratis per akun, langsung dari server, diperbarui otomatis.
- **Approver otomatis** — kartu izin egress disetujui otomatis per akun (cek tiap 3 detik), bisa dimatikan per akun.
- **Suntik Token** — tambah token ke akun yang sudah login, bayar QRIS di dalam aplikasi. Jumlah custom dibatasi sisa slot (`uses_remaining`) akun. Status dicek otomatis, tanpa tombol cek — hanya Batalkan.
- **Skills & MCP Hub** — cari dan pasang skill/MCP dari katalog publik ke akun Muse pilihan.
- **Tools** — handoff konteks antar akun, kartu konteks, statistik pemakaian.
- **Keamanan** — kunci PIN, backup/restore JSON. Aplikasi tidak pernah mengirim cookie atau password Muse kamu ke server Suntik Token; yang dikirim hanya kode referral akun.
- **Desain** — Material 3, aksen lime, tema terang/gelap/AMOLED/blur, UI adaptif mengikuti ukuran layar.

## Build dari source

Butuh JDK 17 + Android SDK 35.

```sh
bash build-apk.sh          # release bertanda tangan -> MuseDesk-<versi>-release.apk
bash build-apk.sh debug    # app/build/outputs/apk/debug/app-debug.apk
```

Build release butuh keystore sendiri: buat `keystore.properties` dan folder `signing/` (tidak ikut di repo ini).

## Kredit & lisensi

- Engine/fitur: [muse-desk](https://github.com/Uki1206/muse-desk) (MIT)
- Desain: [WA Bot Engine](https://github.com/zlyvo/wa-bot-engine) v4.10 (MIT) — lihat `LICENSE-wa-bot-engine`
- Pola kuota/daftar obrolan: muse-switcher (MIT) — lihat `LICENSE-muse-switcher`
- Font: Plus Jakarta Sans (SIL OFL 1.1)

MuseDesk adalah proyek komunitas dan tidak berafiliasi dengan Meta.
