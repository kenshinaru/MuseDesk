# MuseDesk Android — Blueprint Gabungan

> Catatan 0.9.0: WebDAV sync dihapus atas permintaan user; penyebutannya di bawah tinggal riwayat rancangan.

- **Engine/fitur:** muse-desk v1.6.6 (`Uki1206/muse-desk`, Electron + React, ±16.600 baris)
- **Kulit/desain:** WA Bot Engine v4.10 (Kotlin + Jetpack Compose) — lihat `../wa-bot-engine-v4.10/DESIGN-EXTRACTION.md`
- **Target:** APK Android native (Kotlin/Compose), bukan Electron, bukan WebView wrapper dari UI muse-desk.
- Kedua repo MIT; pertahankan notice copyright masing-masing. Font Plus Jakarta Sans OFL.

## Inti engine muse-desk

Multi-account manager untuk web AI/personal agent. Tiap akun = sesi browser terisolasi
(partisi `persist:muse-acct-<id>` di Electron) yang membuka URL preset/custom:
Muse AI, Manus, Genspark, Coze, Perplexity, Poe, ChatGPT, Gemini, AI Studio, Claude,
Grok, NotebookLM, DeepSeek, Doubao, Qwen, Kimi, Yuanbao, ChatGLM, ERNIE, MiniMax.

Di atasnya ada lapisan otomasi lewat injeksi JavaScript ke halaman (DOM composer):
broadcast prompt, context handoff, theater dua Muse, context cards, audit/sync
Skills & MCP, sync profil (nama/avatar), monitor aktivitas/balasan.

## Padanan Android

| Electron | Android |
|---|---|
| `session.fromPartition("persist:muse-acct-<id>")` | `androidx.webkit` ProfileStore: satu `Profile` per akun via `WebViewCompat.setProfile()` sebelum load. Cookie/storage/service worker terpisah per profil. Syarat runtime: `WebViewFeature.MULTI_PROFILE` (WebView modern). Bila tidak didukung: tampilkan peringatan, akun berbagi profil default. |
| `WebContentsView` per akun, toggle visibility | Satu `WebView` per akun aktif (maks. 3, mengikuti `maxActiveAccounts`), disembunyikan/ditampilkan tanpa reload; sisanya hibernasi (destroy WebView, profil tetap di disk). |
| Split screen 25–75% | Split vertikal dua WebView di layar lebar/landscape; di portrait jadi mode banding bergantian. |
| `executeJavaScript` | `WebView.evaluateJavascript` — skrip DOM theater/broadcast/handoff/profileSync bisa diporting hampir apa adanya. |
| Store JSON + safeStorage | DataStore/Room untuk akun, context cards, extensions; rahasia (PIN, WebDAV) di Android Keystore (pola Vault WA Bot Engine). |
| Proxy per akun (`ses.setProxy`) | Tidak ada padanan bersih per-WebView di Android. Tunda; opsi: proxy global app via `ProxyController` (androidx.webkit) bila benar-benar dibutuhkan. |
| User-agent switching | `WebSettings.userAgentString` per WebView. |
| Download manager | `DownloadManager` Android + cookie dari profil akun. |
| Notifikasi balasan selesai | Notification Android dari activity monitor JS. |
| PIN lock | Layar PIN Compose + hash di Keystore; opsi biometrik. |
| WebDAV sync terenkripsi (scrypt + AES-256-GCM) | Porting logika `webdavSync.ts` ke Kotlin; format file dipertahankan agar bisa tukar data dengan desktop. |
| Backup/restore zip | Storage Access Framework (pola backup WA Bot Engine). |

## Fitur: porting / adaptasi / buang

### Porting langsung (inti)
- CRUD akun: nama, URL preset/custom, grup, pin, catatan, warna/avatar, cooldown.
- Isolasi sesi per akun, ganti akun instan tanpa reload, hibernasi otomatis/manual, preload.
- Tab per akun (sederhana), back/forward/reload, zoom, find in page, mute.
- Sync profil Muse (nama/avatar dari DOM), accent dinamis dari avatar (opsional, di atas sistem aksen WA).
- Broadcast prompt ke banyak akun, context handoff antar akun, context cards.
- Theater dua Muse (debat/kritik/relay, auto-relay) — di portrait tampil bergantian.
- Skills & MCP Hub: audit dari akun utama, sync ke akun lain (injeksi DOM).
- Scheduled tasks digest lintas akun.
- PIN lock, backup/restore, import/export konfigurasi, WebDAV sync.
- Monitor balasan + notifikasi, indikator generating/unread, auth-expiry.

### Adaptasi mobile
- Quick Ask global shortcut → widget / Quick Settings tile / shortcut launcher.
- Screenshot snip global → share-sheet / ambil gambar dari galeri lalu tempel ke akun.
- Command palette Ctrl+K → pencarian akun/fitur di tab Home.
- Mini companion always-on-top → picture-in-picture atau bubble (opsional, fase akhir).
- Split screen → khusus landscape/tablet.

### Buang (desktop-only)
- Tray, minimize-to-tray, Mica, window bounds, always-on-top window, pop-out window.
- Shortcut keyboard global (Ctrl+1~9, Alt+Shift+*) — sisakan shortcut keyboard fisik bila ada.
- Auto-update Electron; ganti cek rilis GitHub + unduh APK manual.
- Sidebar/titlebar/tema Warm Folio muse-desk — seluruh kulit diganti desain WA Bot Engine.

## Pemetaan desain WA Bot Engine → MuseDesk Android

5 tab bawah custom (ikon garis, indikator pill aksen):

1. **Home** — hero card gelap: akun aktif + status (generating/idle/cooldown), switch preload/notifikasi; ActionRow akun terakhir & broadcast; Metrics (akun aktif, generating, tasks hari ini) + sparkline aktivitas.
2. **Accounts** — daftar akun per grup (ActionRow avatar+nama+status dot), tambah akun (editor layar penuh: preset URL, nama, grup, UA, catatan), swipe/long-press: hibernate, cooldown, hapus sesi, edit.
3. **Stage** — WebView akun aktif layar penuh; bar atas ringkas: avatar akun, tab strip, menu (reload, find, zoom, split, handoff, broadcast). Tab bar bawah disembunyikan saat keyboard tampil (pola WA).
4. **Tools** — Broadcast, Handoff, Theater, Context Cards, Skills & MCP Hub, Tasks digest. Masing-masing panel/editor layar penuh pola WA.
5. **Settings** — Appearance WA (6 tema termasuk Blur/AMOLED, 8 aksen + custom, sudut kartu, skala teks, font, bahasa ID/EN), PIN lock, WebDAV sync, backup/restore, batas akun aktif, hibernasi otomatis, tentang.

Komponen dipakai ulang: `AppTheme`, `GlassBackground`, `Panel`, `Field`, `Toggle`,
`Pick`, `FullEditor`, `FeedbackSheet`, `TabBar`, `ActionRow`, `EmptyPanel`,
`AccentPicker`, `ThemePicker`, splash `LaunchScreen` (logo baru).

## Urutan bangun yang disarankan

### Fase 1 — MVP yang bisa dipakai harian
- Kerangka Compose + tema WA utuh, 5 tab, splash.
- Akun CRUD + preset URL, ProfileStore per akun, Stage WebView (login Muse/ChatGPT/dll),
  ganti akun tanpa reload (maks. 3 WebView hidup), hibernasi.
- Settings appearance + PIN sederhana + backup/export JSON.
- Build APK debug, tes di HP: login dua akun Muse berbeda, pastikan sesi tidak bocor.

### Fase 2 — Otomasi khas muse-desk
- Injeksi DOM: broadcast, handoff, context cards, sync profil/avatar.
- Activity monitor + notifikasi balasan, cooldown, tasks digest.

### Fase 3 — Lanjutan
- Theater dua Muse, Skills & MCP Hub, WebDAV sync terenkripsi, split landscape,
  widget Quick Ask, PiP.

## Risiko yang harus diuji paling awal

1. **Login Google/OAuth di WebView** — sebagian provider menolak WebView tertanam.
   Muse-desk desktop mengakalinya dengan user-agent switching; di Android perlu
   dibuktikan per provider (Muse, ChatGPT, Gemini) pada Fase 1 sebelum lanjut.
2. **MULTI_PROFILE** tidak ada di WebView lama → isolasi akun gagal; wajib cek runtime
   dan beri peringatan jelas, jangan diam-diam berbagi sesi.
3. **Injeksi DOM** rapuh terhadap perubahan UI muse.ai; skrip theater/profileSync
   desktop jadi titik awal, bukan jaminan.
4. Memori: banyak WebView hidup itu berat; batas 3 aktif + hibernasi agresif.
