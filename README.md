# MuseDesk

Aplikasi Android untuk mengelola banyak akun Muse dalam satu tempat.
Approver jalan 24 jam di server, jadi kartu izin Muse ter-approve otomatis
tanpa harus pencet-pencet lagi.

<p align="center">
  <img src="docs/screenshot.jpg" alt="Beranda MuseDesk" width="320">
</p>

## Download

[**Download versi terbaru**](https://github.com/kenshinaru/MuseDesk/releases/latest)

Ukuran sekitar 5,4 MB, khusus arm64 (HP Android 64-bit).
Update berikutnya bisa langsung dari aplikasi lewat **Pengaturan**.

## Fitur

- **Multi-akun** — banyak akun Muse, masing-masing terisolasi, bisa tidur/pin,
  cari, dan lihat sisa kuota token per akun.
- **Approver 24 jam** — kartu izin di-approve otomatis dari server.
  Semua akun yang login di aplikasi ikut terdaftar, bukan cuma satu.
  Kalau server tidak terjangkau, approver di HP mengambil alih sebagai cadangan.
- **VPN bawaan** — rute Default Server SG, URnetwork residential
  JP / US / KR / PH / VN, WARP gratis, atau impor config WireGuard `.conf`
  dari provider lain. Hanya trafik MuseDesk yang masuk tunnel, dan koneksi
  ditutup kalau tunnel belum siap, jadi IP asli tidak bocor ke server Muse,
  termasuk saat tambah akun baru. Zona waktu dan bahasa mengikuti negara exit,
  geolokasi dan WebRTC diblokir.
- **Chat native** — markdown penuh, tombol opsi, gambar dan video tampil
  langsung di chat. Bisa pindah ke WebView kapan saja dari menu.
- **Kontrol HP** — Muse bisa membaca layar dan menggerakkan HP lewat
  Aksesibilitas Android: tap, swipe, ketik, buka aplikasi. Mati secara
  bawaan, ada mode konfirmasi, bar melayang Jeda/Stop, dan aplikasi
  bank/pembayaran serta kolom password/OTP tidak disentuh.
- **Impor banyak akun via cookie** — dari file atau tempel langsung.
  Format JSON, Netscape `cookies.txt`, Cookie header, atau per baris.
  Ada laporan terimpor / sudah ada / gagal per akun.
- Broadcast prompt ke banyak akun, backup terenkripsi password, kunci PIN,
  tema gelap/terang, bahasa Indonesia/Inggris.

## Aktifkan Approver

1. Buka MuseDesk, login akun Muse kamu.
2. Di beranda, nyalakan **Approver**, lalu tap **Hubungkan**.
3. Kamu diarahkan ke bot Telegram. Tap **✅ Setuju**.
4. Selesai. Approver aktif otomatis, tanpa kode dan tanpa tombol tambahan.

Sesi login disimpan terenkripsi di server untuk persetujuan otomatis.
Menonaktifkan Approver di aplikasi menghapus sesi itu dari server.

## Catatan install

APK ini diinstall dari luar Play Store dan memakai Aksesibilitas untuk
Kontrol HP. Di Indonesia, Play Protect bisa memblokir aplikasi sideload
yang meminta Aksesibilitas, walaupun isinya bukan malware.

Kalau muncul peringatan:

1. Tap **More details > Install anyway** bila tersedia.
2. Kalau tombol itu tidak ada, matikan sementara **Scan apps with
   Play Protect** (Play Store > profil > Play Protect > pengaturan),
   install, lalu nyalakan lagi.
3. Setelah terinstall, kalau sakelar Aksesibilitas abu-abu:
   **Pengaturan > Aplikasi > MuseDesk > ⋮ > Allow restricted settings**,
   lalu aktifkan **MuseDesk Kontrol HP** di menu Aksesibilitas.

Kontrol HP tidak wajib. Approver, VPN, dan chat tetap jalan tanpa itu.

## Build

Butuh JDK 17 dan Android SDK 35.

```sh
bash build-apk.sh          # release bertanda tangan -> MuseDesk-<versi>-release.apk
bash build-apk.sh debug    # app/build/outputs/apk/debug/app-debug.apk
```

Test tampilan (opsional, berat):

```sh
./gradlew -PuiTest testDebugUnitTest --tests '*UiRenderTest*'
```

## Kredit & lisensi

Engine/fitur mengacu pada [muse-desk](https://github.com/Uki1206/muse-desk)
(MIT), desain dari [WA Bot Engine](https://github.com/zlyvo/wa-bot-engine)
v4.10 (MIT), pola daftar obrolan dan kuota dari muse-switcher (MIT,
`LICENSE-muse-switcher`). Font Plus Jakarta Sans (OFL).
Teks lisensi ikut di dalam APK (`assets/*LICENSE*`).

Proyek ini tidak berafiliasi dengan Meta.
