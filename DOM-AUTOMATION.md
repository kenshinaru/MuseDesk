# MuseDesk — Inventaris Otomasi DOM & Catatan Porting Android

Hasil bedah `~/workspace/muse-desk/electron/theater.ts`, `profileSync.ts`,
`activityMonitor.ts`, `extensions.ts`, dan bagian broadcast/handoff/context-card/
extensions di `viewManager.ts` (alur theater relay ada di renderer
`src/components/TheaterBar.tsx`, dicatat seperlunya). Semua selector dikutip persis
dari kode. Repo MIT — pertahankan notice copyright bila skrip dipakai ulang.

## 0. Pola umum semua skrip

- Semua skrip DOM berbentuk IIFE `(() => { ... })()` yang di-`executeJavaScript(script, true)`
  (parameter kedua = userGesture di Electron) dan mengembalikan nilai primitif/objek/array.
- Hampir semua mendefinisikan `isVisible(el)` lokal: cek `getComputedStyle`
  (`display:none`, `visibility:hidden`, kadang `opacity:0`) + `getBoundingClientRect()`
  berukuran > 0. Untuk composer syaratnya lebih ketat: `r.width > 40 && r.height > 16`.
- **Composer selalu dicari dengan urutan yang sama:**
  1. Exact Muse: `textarea[aria-label="消息"], textarea[aria-label="Message"]`
  2. Fallback generik, diurutkan dari yang paling bawah layar, hanya yang
     `top >= window.innerHeight * 0.45`:
     `textarea, [contenteditable="true"], input[type="text"], input:not([type])`
     (varian `HAS_COMPOSER_SCRIPT` hanya `textarea, [contenteditable="true"]`;
     varian ekstraksi pesan memakai `textarea, [contenteditable="true"], input`).
- Teks yang disuntikkan selalu di-embed dengan `JSON.stringify(text)` di sisi host,
  tidak pernah konkatenasi mentah.
- Kegagalan skrip ditelan `try/catch` di wrapper dan berubah jadi `false`/`null` —
  tidak ada error detail yang naik ke UI selain pesan generik per fitur.

## 1. Inventaris skrip DOM

### 1.1 `theater.ts` — composer, kirim, ekstraksi pesan, side chat

| Nama | Tujuan | Selector / strategi | Fallback | Return |
|---|---|---|---|---|
| `buildExtractLastReplyScript(maxLength)` | Ambil balasan assistant terakhir (default dipanggil dengan 1500 char; audit memakai 12000) | Tier 1: `[class*="hatch-agent-bubble-bg"]`, bukan `BUTTON`, visible, tanpa `textarea, input` di dalam, min 12×12px. Pilih yang `bottom` terbesar di viewport (`bottom > 60 && bottom <= innerHeight + 80`) | Tier 2 heuristik geometri (lihat bawah) | `string \| null`, dipotong `MAX_LEN` + `…`; `MAX_LEN = max(200, floor(maxLength))` |
| `FOCUS_COMPOSER_SCRIPT` | Fokus + klik composer | Exact Muse, lalu fallback generik terbawah | — | `boolean` |
| `HAS_COMPOSER_SCRIPT` | Cek composer siap | Exact Muse, lalu `textarea, [contenteditable="true"]` visible di 45% bawah | — | `boolean` |
| `COMPOSER_NON_EMPTY_SCRIPT` | Verifikasi teks benar-benar masuk / sudah terkirim (composer kosong) | Exact/fallback; baca `value` atau `innerText \|\| textContent` | — | `boolean` |
| `buildDomSetComposerScript(text)` | Tulis teks ke composer lewat DOM | Untuk `textarea`/`input`: setter native dari prototype (`Object.getOwnPropertyDescriptor(proto, 'value').set`) agar framework (React) melihat perubahan, lalu dispatch `InputEvent('input', {bubbles:true, inputType:'insertText', data:TEXT})` + `Event('change')`. Untuk contenteditable: select-all + `document.execCommand('insertText', false, TEXT)` | Contenteditable yang masih kosong: `textContent = TEXT` + dispatch `input` | `boolean` (isi tidak kosong) |
| `FALLBACK_CLICK_SEND_SCRIPT` | Klik tombol kirim | Naik maks. 4 ancestor dari composer sampai ketemu container berisi `button, [role="button"]`; kandidat tombol harus visible, tidak disabled, berada di separuh kanan container (`left >= rect.left + rect.width * 0.5`) dan sejajar vertikal (±24px). Meta tombol = `aria-label` + `title` + `data-testid` + `innerText` | Buang yang cocok `NON_SEND_RE`, utamakan yang cocok `EXPLICIT_SEND_RE`, terakhir ambil yang paling kanan. Composer kosong → return `true` (dianggap sudah terkirim) | `boolean` |
| `DISPATCH_ENTER_SCRIPT` | Kirim via event Enter sintetis | Fokus composer, dispatch `KeyboardEvent('keydown'/'keyup', {key:'Enter', code:'Enter', keyCode:13, which:13, bubbles:true})` | — | `boolean` |
| `buildExtractConversationScript(maxMessages)` | Ambil N pesan terakhir berlabel role (handoff) | Tier 1 Muse, Tier 2A role-attribute/Gemini, Tier 2B heuristik kolom (lihat bawah) | Di wrapper: bila kosong, pakai `extractLastAssistantReply` sebagai satu pesan assistant | `Array<{role, text}>`, `MAX_MSGS` di-clamp 1–20 |
| `IS_EMPTY_NEW_SIDE_CHAT_SCRIPT` | Deteksi sedang di side chat baru yang kosong | TreeWalker teks, cocok `/^(新旁聊\|New\s*side\s*chat)$/i`, posisi teks `bottom <= 76` | — | `boolean` |
| `TOP_LEFT_BACK_BTN_SCRIPT` | Cari tombol back kiri-atas | `button` visible, `top < 64 && left < 64`, maks 48×48, kecuali `[data-testid="hatch-chat-switcher-trigger"]`; verifikasi `document.elementFromPoint(cx, cy)` memang tombol itu/anaknya | — | `{x, y} \| null` (titik tengah) |
| `getClickableCenter(wc, selector)` | Titik tengah elemen yang benar-benar bisa diklik | Selector bebas; visible, di dalam viewport, lolos uji `elementFromPoint` | — | `{x, y} \| null` |
| `sendRealClick(wc, x, y)` | Klik "asli" level input Electron | `wc.sendInputEvent({type:'mouseDown', button:'left', clickCount:1})`, jeda 25ms, `mouseUp` | — | void |

Regex penting di `theater.ts` (persis dari kode):

```js
const SKIP_RE = /^(聊天|通话|邀请|旁聊|新旁聊|主聊天|消息|搜索|分享我的新形象|我换新形象啦|已连接|未连接|连接中|选项\d+|\d{1,2}:\d{2})$/i;
const NON_SEND_RE = /语音|voice|mic|microphone|附加|attach|upload|上传|stop|停止|pause|暂停/i;
const EXPLICIT_SEND_RE = /发送|send|submit|提交/i;
```

Filter bubble (`isFilteredBubbleText`): buang teks yang cocok `SKIP_RE`, yang diawali
`[以下为双 Muse 趣味互动剧场`, `【来自 `, `[Dual-Muse Theater`, `[From ` (prefix theater
sendiri, supaya relay tidak memantul), dan kartu ganti avatar
(`我换新形象啦` + `分享我的新形象`).

**Tier 2 `buildExtractLastReplyScript`** (bila class Muse tidak ketemu, mis. provider lain):
tentukan kolom chat dari kotak composer (naik maks. 4 ancestor yang punya border-radius/
background), lalu scan `div, article, section, p` di atas composer, di dalam kolom,
lebar ≤ 96% kolom, tinggi ≤ 85% viewport, teks ≤ 4000 char. Bubble rata-kanan
(user) dibuang: `distRight < distLeft - 12 && r.left > colLeft + colWidth * 0.14`.
Kandidat yang membungkus bubble user atau membungkus satu bubble berwarna lain dibuang.
Urutkan: `bottom` terbesar (toleransi 20px), lalu yang punya background, lalu teks terpanjang.

**Tier `buildExtractConversationScript`:**
1. Muse: `[class*="hatch-chat-groupable-bubble"], [class*="hatch-agent-bubble-bg"]`,
   dedupe elemen yang membungkus elemen lain dengan teks ≥85% sama. Role = assistant bila
   class mengandung `hatch-agent-bubble-bg` (sendiri atau anaknya), selain itu dari
   perataan kanan (`distRight < distLeft - 14 && r.left > colLeft + colWidth * 0.16` → user).
2. ChatGPT dsb: `[data-message-author-role]` dengan nilai `user`/`assistant`/`model`.
3. Gemini: `user-query, message-content` (tag `USER-QUERY` = user).
4. Heuristik: `div, article, section` ber-background visible di kolom chat, teks ≤ 3500,
   role dari perataan kanan, urut `top`, buang yang membungkus kandidat lain.

Wrapper host di `theater.ts`:

- `extractLastAssistantReply(wc, maxLength = 1500)` → string ter-trim atau `null`.
- `waitForComposerReady(wc, timeoutMs = 12_000)` — poll `HAS_COMPOSER_SCRIPT` tiap 250ms,
  hanya saat `!wc.isLoading()`; return false saat timeout/`isDestroyed`.
- `injectMessageUniversal(wc, text, autoSend, isVisible)` — mesin suntik utama (alur di §2.0).
- `injectTheaterMessage(wc, text, autoSend)` = `injectMessageUniversal(..., isVisible=true)`
  **selalu** — dipakai theater, audit, dan sync extensions walau akun mungkin tidak terlihat.
- `extractRecentConversation(wc, maxMessages = 6, maxChars = 2400)` — ambil pesan, fallback
  balasan terakhir, lalu pilih dari yang terbaru selama total ≤ `maxChars` (biaya per pesan
  `text.length + 14`; satu pesan raksasa dipotong `maxChars - 1` + `…`). `formatted` =
  baris `User: ...` / `Assistant: ...` dipisah `\n\n`.
- `pasteImageIntoComposer(wc, image)` — fokus composer, `clipboard.writeImage`,
  `wc.focus()`, `wc.paste()`, tunggu 340ms. Murni Electron.
- `sendComposerSubmit(wc, isVisible)` — submit tanpa menulis teks (quick-ask gambar saja):
  fokus; bila visible kirim Enter asli + tunggu 180ms; **selalu** lanjut klik tombol kirim
  (skrip inline duplikat logika `FALLBACK_CLICK_SEND_SCRIPT`); bila klik gagal dan tidak
  visible, `DISPATCH_ENTER_SCRIPT`.
- `clickNewSideChat(wc)` — alur di §2.6.

### 1.2 `activityMonitor.ts` — indikator generating & selesai

`ACTIVITY_PROBE_SCRIPT` (sengaja ringan: `textContent` + `offsetParent`, tanpa reflow):

```js
const stopSelectors = [
  'button[aria-label*="停止"]',
  'button[aria-label*="Stop"]',
  'button[title*="停止"]',
  'button[title*="Stop"]',
  'button[data-testid*="stop"]',
  '[data-testid="stop-button"]'
];
const bubbleGroups = [
  '[class*="hatch-agent-bubble-bg"]:not(button)',
  '[data-message-author-role="assistant"]',
  'message-content',
  '.ds-markdown'
];
```

- `hasStopButton`: ada tombol stop visible (`offsetParent !== null`), tidak disabled.
- Bubble assistant: grup selector **pertama yang menghasilkan node** dipakai (tidak digabung).
  `assistantCount` = jumlah node; teks terakhir yang tidak kosong jadi
  `lastReplyHash = lastText.length + ':' + lastText.slice(-64)` dan
  `lastReplyPreview` = 90 char pertama setelah whitespace dirapikan. Plus `url: location.href`.
- `probeAccountActivity(wc)` → objek probe atau `null`.
- `evaluateActivityStep(tracker, probe)` — state machine murni:
  - Belum seeded / URL berubah → seed ulang, tidak pernah `justCompleted`
    (anti notifikasi palsu saat load/navigasi).
  - `hasStopButton` **atau** hash berubah dengan count tidak turun (`replyAdvanced`)
    → `isGenerating = true`, `stableTicks = 0`. Jadi streaming tanpa tombol stop pun terdeteksi.
  - Sedang generating lalu probe tenang → `stableTicks += 1`; pada `stableTicks >= 1`
    (tick tenang pertama) selesai: `justCompleted` hanya bila hash ada dan beda dari
    `lastNotifiedHash` (anti notifikasi dobel).
- Polling di `viewManager`: timer 2500ms per tick. Akun urgent (generating atau dalam
  `watchBoostUntil`) di-probe tiap tick; visible non-urgent tiap 2 tick (±5 dtk);
  tersembunyi/minimized tiap 5 tick (±12,5 dtk). Skip akun loading, halaman login,
  atau yang sedang di-probe. `watchBoostUntil` diset +90 detik setiap broadcast/handoff/
  context-card/quick-ask terkirim, dan membuat akun kebal hibernasi + background throttling
  dimatikan selama generating/boost. `justCompleted` → tandai unread bila tidak visible,
  notifikasi OS bila (tidak visible atau window tidak fokus) dan setting mengizinkan
  dan akun tidak muted.

### 1.3 `profileSync.ts` — nama/avatar Muse + scheduled tasks

- `isMuseHost(url)`: host `muse.ai`/`*.muse.ai`, `museai.cc`/`*.museai.cc`,
  `musedam.cc`/`*.musedam.cc`.
- `EXTRACT_CUSTOM_SITE_PROFILE_SCRIPT` (non-Muse): nama dari `document.title`
  (ambil segmen terakhir setelah pemisah `-|–|—|·|\|`, maks 24 char), fallback segmen
  pertama hostname yang dikapitalisasi. Avatar dari berurutan:
  `link[rel="apple-touch-icon"]`, `link[rel="apple-touch-icon-precomposed"]`,
  `link[rel~="icon"]`, `link[rel="shortcut icon"]`, terakhir `origin + '/favicon.ico'`.
- `EXTRACT_MUSE_PROFILE_SCRIPT`: tiga layout berurutan, yang pertama berhasil menang.
  Selalu sekalian mengekstrak scheduled tasks (di bawah).
  - **Layout 0 (exact):** `[role="button"][aria-label]` di `top <= 120`, `aria-label`
    lolos validasi nama; media di dalam tombol (28–96px), atau di tombol peer ber-label sama.
  - **Layout A (panel kanan):** anchor teks status persis
    `/^(已连接|未连接|连接中|在线|离线|Connected|Disconnected|Connecting|Online|Offline)$/i`
    di paruh kanan (`left >= innerWidth * 0.48` bila lebar > 720); naik maks. 6 ancestor
    (kartu ≤560×520), media 40–260px di atas teks status, nama = teks valid pertama
    di antara bawah avatar dan teks status.
  - **Layout B (header):** media melingkar 32–96px di `top <= 110`; nama = teks valid
    di 150px teratas, berjarak vertikal −4..44px dari bawah avatar dan |dx pusat| ≤ 120,
    skor jarak `dy + dx * 0.5` terkecil.
  - Kandidat media: `img, canvas, video, [style*="background-image"]`, rasio sisi 0.7–1.4,
    buang yang signature-nya cocok `/favicon|brand-logo|site-logo|wordmark|qr-code|qrcode/i`,
    utamakan yang border-radius melingkar (≥40% atau ≥0.38×sisi terkecil, dicek naik 4 ancestor).
  - Validasi nama `isValidName`: 1–28 char, bukan daftar hitam
    (`muse`, `home`, `settings`, `login`, `已连接`, `聊天`, `设置`, `整理邮件`, dll.),
    bukan slogan (`SLOGAN_RE`), tanpa tanda baca kalimat `，。！？!?`, bukan URL, bukan angka murni.
  - `captureMedia`: `img`/`canvas`/`video` digambar ke canvas 128×128 (cover-crop)
    → `avatarDataUrl` JPEG kualitas 0.9; canvas tainted (cross-origin) → kembalikan
    `avatarSrc` (URL absolut) + `avatarRect`. Background-image → `avatarSrc`.
    SVG data-URL ditolak.
  - **Scheduled tasks:** cari header `/^(\d+\s*项预定任务|预定任务|Scheduled\s*tasks?)$/i`
    di panel kanan; panel = ancestor (naik maks. 4) tinggi ≥120 lebar ≤520; berhenti di
    `/^(查看所有预定任务|今天|Today)$/i` atau 320px di bawah header; parse baris jadi
    `{title, timeText, frequency}` dengan pola waktu
    `/(明天|今天|后天|周[一二三四五六日天]|\d{1,2}:\d{2}|\d+月\d+日|AM|PM)/i` dan frekuensi
    `/^(每日|每天|每周|每月|一次|工作日|Daily|Weekly|Monthly|Once)$/i`; maks. 12 tugas.
- Rantai fallback avatar di host (`extractAndSyncProfile`):
  1. `avatarDataUrl` dari canvas;
  2. `avatarSrc` → `imageUrlToDataUrl`: `ses.fetch` (session partisi akun, timeout 5 dtk
     via AbortController) → `nativeImage` resize 96×96 → PNG bila < 32768 byte, selain itu JPEG 90;
  3. `avatarRect` → `captureAvatarRegion`: `wc.capturePage(rect)` (min 24×24) → resize 96 → JPEG 90.
- Pemicu di `viewManager`: `scheduleProfileSync` pada 2200ms dan 6500ms setelah halaman
  siap; poll tiap 45 dtk untuk akun visible host Muse (yang sudah tersinkron hanya tiap
  4 tick ≈ 180 dtk; skip bila nama+avatar custom, loading, atau halaman login).
  Nama/avatar hasil sync tidak menimpa yang custom kecuali `force`.

### 1.4 `extensions.ts` — bukan DOM, melainkan prompt

Tidak ada skrip DOM di file ini. Audit/sync Skills & MCP dilakukan dengan **mengirim
prompt ke Muse itu sendiri** lewat `injectTheaterMessage`, lalu mem-parse balasannya:

- `getAuditExtensionsPrompt(lang)` — prompt zh/en: inventarisir custom Skills + MCP/Connector,
  larang output secret, wajib balas satu blok ```` ```json ```` berisi array
  `{kind: "skill"|"mcp", name, description, skillContent?}` /
  `{kind:"mcp", name, description, mcpUrl?, mcpTransport, mcpCommand? (zh saja), mcpAuth}`,
  `[]` bila kosong.
- `parseAuditReply(replyText, accountId)` — ambil blok fenced ```` ```json ```` pertama,
  fallback substring `[` pertama s.d. `]` terakhir; `JSON.parse`; saring item valid
  (`kind` skill/mcp + `name` tidak kosong). Default: transport `streamable-http` bila ada
  `mcpUrl` selain itu `stdio`; auth `oauth` bila ada URL selain itu `none`.
  Hasil draft ditandai `installedAccountIds: [accountId]`, `sourceAccountId: accountId`.
- `buildSyncPrompt(ext, lang)` — satu item: MCP remote → prompt bahasa Inggris selalu
  ("Create a Custom Connector…", transport/auth label); MCP stdio lokal dan Skill →
  prompt sesuai bahasa, Skill menyertakan isi `skillContent` dalam blok ```` ```markdown ````
  (fallback `# {name}\n\n{description}`).
- `buildBatchSyncPrompt(extensions, lang)` — gabungan tiga seksi: Remote MCP,
  Local/Stdio MCP, Skills, dalam satu prompt.

## 2. Alur fitur

### 2.0 Mesin suntik bersama — `injectMessageUniversal(wc, text, autoSend, isVisible)`

1. Tolak bila `wc` destroyed atau teks kosong.
2. Bila `isVisible`: `FOCUS_COMPOSER_SCRIPT` → `wc.focus()` → `wc.insertText(text)`
   (input teks asli Electron) → verifikasi `COMPOSER_NON_EMPTY_SCRIPT`.
3. Bila belum masuk (atau tidak visible): `buildDomSetComposerScript(text)`.
   Masih gagal → `false`.
4. Bila `autoSend`:
   - Visible: Enter asli (`sendInputEvent keyDown/keyUp Return`), tunggu 180ms,
     bila composer masih berisi → `FALLBACK_CLICK_SEND_SCRIPT`.
   - Tidak visible: tunggu 120ms → klik tombol kirim, tunggu 140ms,
     bila masih berisi → `DISPATCH_ENTER_SCRIPT`.
5. Return `true` **tanpa verifikasi akhir** bahwa pesan benar-benar terkirim —
   false-positive mungkin bila klik/Enter tidak berefek. Satu-satunya verifikasi
   adalah composer tidak kosong sebelum kirim.

### 2.1 Broadcast — `viewManager.broadcastPrompt(ids, text, {openNewSideChat, splitFirstTwo})`

1. Trim teks, dedupe ID, buang ID tak dikenal. Teks kosong / target kosong → `{results: []}`.
2. `splitFirstTwo` + ≥2 target → aktifkan split (target 1 primary, target 2 secondary);
   selain itu aktifkan target pertama bila belum visible.
3. **Sequential** per target (bukan paralel): tandai `lastActiveAt`, `ensureAccountHasTab`
   (bangunkan dari hibernasi), `enforceMaxActiveAccounts` dengan seluruh target sebagai
   protected set, perbaiki bounds view 0×0 jadi ukuran stage (fallback 900×700) agar
   heuristik geometri DOM bekerja, `setBackgroundThrottling(false)`,
   `watchBoostUntil = now + 90_000`.
4. `waitForComposerReady(wc, 12_000)` → gagal: hasil per-akun `ok:false, "Composer not ready"`, lanjut target berikut.
5. Opsi side chat (hanya host Muse): `clickNewSideChat`, tunggu 450ms, `waitForComposerReady(wc, 4000)` (hasilnya diabaikan).
6. `injectMessageUniversal(wc, text, autoSend=true, isAccountVisible(id))`.
7. Jeda 150ms antar target. Return `results[]` per akun (`ok` + `error` opsional).

### 2.2 Handoff — `extractConversationContext` + `handoffConversation(req)`

1. UI mengambil konteks sumber: `extractRecentConversation(wc, 6)` (default UI 6 pesan,
   maks 2400 char) → `formatted` untuk diedit user.
2. Submit: validasi akun sumber/target ada dan teks tidak kosong.
3. Aktifkan akun target (jadi visible), `setBackgroundThrottling(false)`,
   `waitForComposerReady(wc, 15_000)` → timeout = error "composer timed out, pastikan
   sudah login di halaman chat".
4. Opsi `openNewSideChat` (default UI true, hanya host Muse): klik side chat baru,
   tunggu 450ms, tunggu composer 4000ms.
5. `injectMessageUniversal(wc, text, autoSend, isVisible=true)`.
6. Bila `autoSend`: `watchBoostUntil` target +90 dtk. Bila `sourceCooldownMinutes > 0`:
   set cooldown akun sumber (dicek timer 15 dtk; `cooldownUntil = now + menit*60_000`).
   Cooldown bersifat penanda UI/pemilihan target, tidak memblokir inject secara paksa.

### 2.3 Theater relay — `TheaterBar.tsx` + tiga IPC tipis di viewManager

Prasyarat: split aktif, dua akun (primary/secondary). Mode preset hanya mengganti
prefix prompt: debate / critique / story (≤60 kata) / chat (tanpa prefix).
Prefix anti-polusi memori (default aktif):
`[Dual-Muse Theater Mode: casual entertainment only. Do NOT write or modify my long-term memory or personal preferences]\n`
(versi zh: `[以下为双 Muse 趣味互动剧场，仅供娱乐讨论，请勿写入或修改我的长期记忆与个人偏好]\n`).

- **Buka side chat dua sisi:** `theaterNewSideChat` paralel untuk kedua akun
  (`Promise.all`), status dilaporkan per sisi.
- **Relay manual sekali:** `theaterExtractLastReply(from)` (1500 char) → payload
  `{prefix}[From {from.name}]: {reply}` (zh: `【来自 {name}】：{reply}`) →
  `theaterSendText(to, payload, autoSend=true)`. Reply kosong → status "tunggu selesai".
  Prefix anti-memori disertakan **setiap** relay manual bila guard aktif.
- **Opener saja:** kirim `{prefix}{preset.promptPrefix}{topic}` ke primary.
- **Auto-relay** (`rounds` default 3 → `totalSteps = rounds * 2`):
  1. Catat `prevReply` speaker, kirim opener ke speaker (primary).
  2. Per step: `waitForStableNewReply(speaker, prevReply)` — poll ekstraksi tiap 1500ms,
     deadline 45 dtk; balasan dianggap selesai bila teks baru (≠ prevReply) **stabil
     2 tick berturut-turut** (≈3 dtk). Timeout mengembalikan kandidat terakhir yang
     sempat terlihat (bisa parsial), atau `null` bila tidak ada sama sekali → berhenti.
  3. Step terakhir → selesai tanpa relay. Selain itu catat `listenerPrev` **sebelum**
     mengirim, relay ke listener (prefix anti-memori hanya pada step 1), tukar peran,
     `prevReply = listenerPrev`.
  4. Tombol stop (`stopRef`) dan menutup theater/split mematikan loop di titik poll
     berikutnya. Gagal kirim di tengah → loop berhenti dengan status error.

### 2.4 Inject context card — `viewManager.injectContextCard(cardId, accountId, autoSend)`

Aktifkan akun target → `setBackgroundThrottling(false)` →
`waitForComposerReady(wc, 12_000)` → `injectMessageUniversal(wc, card.content, autoSend, true)`.
Bila terkirim: `watchBoostUntil` +90 dtk. Isi kartu dikirim apa adanya tanpa pembungkus.

### 2.5 Audit & sync Skills/MCP — `viewManager` + `extensions.ts`

- **Audit:** `auditAccountExtensions(id)` — aktifkan akun bila belum ada tab, lalu
  `injectTheaterMessage(wc, getAuditExtensionsPrompt(lang), autoSend=true)`.
  **Tanpa** `waitForComposerReady` — composer belum siap = langsung gagal.
  User menunggu Muse selesai membalas sendiri.
- **Import:** `importExtensionsFromReply(id)` — akun harus sudah loaded (tidak hibernasi);
  `extractLastAssistantReply(wc, 12000)` → `parseAuditReply` → `store.upsertExtensionsFromAudit`.
  Gagal bila: akun tidur, balasan kosong, atau tidak ada item JSON valid.
- **Sync satu:** `syncExtensionToAccount(extId, targetId)` — aktifkan target bila perlu,
  inject `buildSyncPrompt`, lalu **langsung** tandai target di `installedAccountIds`
  begitu inject berhasil — tidak menunggu/memverifikasi Muse benar-benar memasangnya.
- **Sync batch:** `syncAllExtensionsToAccount(targetId, kind)` — saring item yang belum
  terpasang di target (filter kind all/mcp/skill); kosong → error "sudah semua";
  satu prompt `buildBatchSyncPrompt`, tandai semua terpasang sekaligus.
- Konsekuensi: status "terpasang" = "prompt berhasil terkirim", bukan terverifikasi.
  OAuth/konfirmasi instalasi tetap butuh interaksi manual user di akun target.

### 2.6 Side chat baru — `clickNewSideChat(wc)`

1. `[data-testid="hatch-chat-compose"]` bisa diklik → klik asli → selesai.
2. Header "New side chat" terdeteksi **dan** tidak ada balasan assistant → sudah di
   side chat kosong, selesai tanpa klik.
3. Cari `[data-testid="hatch-chat-switcher-trigger"]`; tidak ada → klik tombol back
   kiri-atas (`TOP_LEFT_BACK_BTN_SCRIPT`), tunggu 380ms, cari trigger lagi.
4. Klik trigger, tunggu 380ms, cari `[data-testid="hatch-chat-compose"]`, klik.
   Tidak ketemu di tahap mana pun → `false` (UI menyuruh klik manual `≡ → 旁聊 +`).

## 3. Katalog selector persis (siap salin)

```text
Composer exact Muse : textarea[aria-label="消息"], textarea[aria-label="Message"]
Composer generik      : textarea, [contenteditable="true"], input[type="text"], input:not([type])
Composer (has-check)  : textarea, [contenteditable="true"]
Bubble assistant Muse: [class*="hatch-agent-bubble-bg"]
Bubble chat Muse     : [class*="hatch-chat-groupable-bubble"], [class*="hatch-agent-bubble-bg"]
Bubble assistant lain : [data-message-author-role="assistant"] | message-content | .ds-markdown
Pesan ber-role        : [data-message-author-role]  (user|assistant|model)
Pesan Gemini          : user-query, message-content
Tombol kirim          : button, [role="button"]  (+ NON_SEND_RE / EXPLICIT_SEND_RE di atas)
Tombol stop           : button[aria-label*="停止"] | button[aria-label*="Stop"]
                        button[title*="停止"] | button[title*="Stop"]
                        button[data-testid*="stop"] | [data-testid="stop-button"]
Side chat baru        : [data-testid="hatch-chat-compose"]
Switcher chat         : [data-testid="hatch-chat-switcher-trigger"]
Profil header Muse    : [role="button"][aria-label]   (top <= 120)
Media avatar          : img, canvas, video, [style*="background-image"]
Favicon situs lain    : link[rel="apple-touch-icon"] | link[rel="apple-touch-icon-precomposed"]
                        link[rel~="icon"] | link[rel="shortcut icon"] | {origin}/favicon.ico
Blok heuristik pesan  : div, article, section, p   (ekstraksi terakhir)
                        div, article, section      (ekstraksi percakapan)
```

Ambang geometri yang berulang: composer di `top >= innerHeight * 0.45`, ukuran
`width > 40 && height > 16`; bubble min 12×12; header profil `top <= 110–150`;
tombol back `top < 64 && left < 64`, ≤48×48; header side chat `bottom <= 76`.

## 4. Porting ke Android WebView `evaluateJavascript`

### Bisa dipakai apa adanya (string skrip sama persis)

- Semua konstanta/builder skrip DOM murni: `FOCUS_COMPOSER_SCRIPT`, `HAS_COMPOSER_SCRIPT`,
  `COMPOSER_NON_EMPTY_SCRIPT`, `buildDomSetComposerScript`, `FALLBACK_CLICK_SEND_SCRIPT`,
  `DISPATCH_ENTER_SCRIPT`, `buildExtractLastReplyScript`, `buildExtractConversationScript`,
  `IS_EMPTY_NEW_SIDE_CHAT_SCRIPT`, `TOP_LEFT_BACK_BTN_SCRIPT`, `ACTIVITY_PROBE_SCRIPT`,
  `EXTRACT_MUSE_PROFILE_SCRIPT`, `EXTRACT_CUSTOM_SITE_PROFILE_SCRIPT`, dan skrip
  `getClickableCenter`. Semuanya hanya memakai DOM standar (`querySelectorAll`,
  `getComputedStyle`, `getBoundingClientRect`, `elementFromPoint`, TreeWalker, canvas 2D).
- Logika host murni: `evaluateActivityStep`, `extractRecentConversation` (pemotongan),
  `parseAuditReply`, semua builder prompt `extensions.ts`, state machine theater relay,
  urutan/timing alur broadcast/handoff/context-card.
- Embed teks: ganti `JSON.stringify(text)` dengan `JSONObject.quote(text)` di Kotlin —
  hasil literal JS-nya setara. Jangan pernah konkatenasi teks user mentah ke skrip.

### Perlu adaptasi mekanik

- **Return value:** `evaluateJavascript` mengembalikan hasil sebagai string JSON-encoded
  (`"true"`, `"\"teks\""`, `"null"`, objek jadi string JSON). Perlu lapisan decode
  (mis. bungkus skrip `JSON.stringify((() => {...})())` lalu parse sekali di Kotlin)
  agar setara `executeJavaScript` yang mengembalikan nilai asli. Perhatikan string besar
  (balasan 12000 char, data URL avatar) tetap lewat jalur ini.
- **Tidak ada parameter userGesture** dan tidak ada `wc.isLoading()`/`isDestroyed()`:
  ganti dengan state `WebViewClient.onPageStarted/onPageFinished` + flag lifecycle sendiri.
  Poll `waitForComposerReady` (250ms) tetap jalan dengan coroutine `delay`.
- **WebView tersembunyi:** heuristik geometri (`getBoundingClientRect`, `innerHeight`,
  `elementFromPoint`, `offsetParent`) menuntut WebView ter-layout dengan ukuran nyata.
  Desktop mengakali bounds 0×0 dengan memaksa 900×700. Di Android jangan `View.GONE`/
  detach WebView akun latar yang masih harus diotomasi — pertahankan ukuran layout
  (mis. di belakang Stage, alpha 0, atau offset di luar layar dengan ukuran tetap),
  kalau tidak semua skrip menganggap composer/bubble tidak visible.
- **Timer & throttling:** tidak ada `setBackgroundThrottling(false)`. WebView yang tidak
  visible bisa di-throttle renderer-nya; probe aktivitas dan tunggu-balasan theater harus
  diasumsikan lebih lambat/tidak jalan saat app di background. `watchBoost` diterjemahkan
  jadi: jangan hibernasi/destroy WebView akun itu selama 90 dtk + probe lebih rapat.
- **Canvas avatar cross-origin** akan tainted sama seperti desktop → fallback `avatarSrc`
  tetap jalur utama, bukan pengecualian.

### Bergantung Electron — harus diganti

| Electron | Pengganti Android | Catatan |
|---|---|---|
| `wc.insertText(text)` (jalur visible utama) | Tidak ada padanan langsung. Andalkan `buildDomSetComposerScript` untuk semua kasus, atau `dispatchKeyEvent` per karakter (lambat, rapuh untuk teks panjang/IME) | Artinya jalur DOM-set yang di desktop jadi fallback, di Android jadi jalur utama — uji khusus di muse.ai (textarea) dan provider contenteditable |
| `wc.sendInputEvent` Enter & `sendRealClick` (mouseDown/Up) | `WebView.dispatchKeyEvent(KeyEvent KEYCODE_ENTER)`, `dispatchTouchEvent` MotionEvent di titik hasil `getClickableCenter` (koordinat CSS px × density, sesuaikan scroll/zoom) | Klik DOM `.click()` di skrip tetap bisa; klik "asli" hanya wajib untuk elemen yang mengabaikan klik sintetis (switcher/compose side chat) — buktikan di perangkat |
| `clipboard.writeImage` + `wc.paste()` (tempel screenshot) | ClipboardManager Android tidak menempel gambar ke WebView secara andal; pakai input file/upload halaman atau share intent | Fitur quick-ask screenshot perlu desain ulang, bukan porting |
| `ses.fetch(avatarSrc)` dengan cookie partisi | HTTP client dengan cookie dari `CookieManager` profil akun (`Profile.getCookieManager()`), timeout 5 dtk yang sama | Avatar Muse kemungkinan butuh cookie sesi; tanpa itu 401/redirect |
| `wc.capturePage(rect)` | `WebView.draw(Canvas)` ke bitmap lalu crop rect (× density) | Hanya bekerja bila WebView ter-layout & sudah ter-render; akun latar mungkin blank |
| `nativeImage` resize/encode | `Bitmap` + `Bitmap.compress` PNG/JPEG, ambang yang sama (96×96, PNG < 32768 byte) | Data URL base64 dibuat manual |
| `Notification` Electron | NotificationManager + channel; klik → buka akun | Kondisi tampil sama: tidak visible/app tidak fokus, hormati mute per akun/global |
| `session.fromPartition` untuk fetch/profil | ProfileStore per akun (lihat MERGE-BLUEPRINT) | Semua skrip berjalan di konteks profil WebView masing-masing secara alami |

### Risiko khusus yang terlihat dari kode

1. **Selector Muse berbasis class hash parsial** (`hatch-agent-bubble-bg`,
   `hatch-chat-groupable-bubble`) dan `data-testid` (`hatch-chat-compose`,
   `hatch-chat-switcher-trigger`) — rapuh terhadap redesign muse.ai, dan layout mobile
   muse.ai di WebView HP bisa berbeda total dari desktop (header, panel kanan profil,
   posisi composer). Layout A/B profil dan ambang `innerHeight * 0.45` wajib divalidasi
   ulang di viewport HP; tier heuristik adalah jaring pengaman, bukan jaminan.
2. **Bahasa UI diasumsikan zh/en.** `aria-label="消息"/"Message"`, regex stop/send,
   daftar hitam nama, header scheduled tasks — UI Muse bahasa Indonesia tidak dicakup
   sama sekali. Tambahkan varian ID (mis. `aria-label="Pesan"`, `Berhenti`, `Kirim`,
   `Obrolan samping baru`) sebelum mengandalkan jalur exact.
3. **Inject tidak memverifikasi terkirim** (§2.0 langkah 5) dan sync extensions menandai
   terpasang sebelum terverifikasi (§2.5) — pertahankan perilaku ini secara sadar atau
   perbaiki dengan probe `ACTIVITY_PROBE_SCRIPT` (hash berubah) sebagai konfirmasi.
4. **Audit/sync tanpa `waitForComposerReady`** (§2.5) — di Android yang load-nya lebih
   lambat, tambahkan tunggu composer 12 dtk seperti broadcast.
5. `injectTheaterMessage` selalu mengklaim visible=true; di Android akun latar yang
   WebView-nya tidak ter-layout akan gagal diam-diam — teruskan flag visible yang jujur.
