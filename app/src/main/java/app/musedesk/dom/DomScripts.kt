package app.musedesk.dom

import app.musedesk.data.STATUS_ACTIVITY
import app.musedesk.data.STATUS_STATE
import app.musedesk.data.STATUS_TIME
import org.json.JSONObject

/**
 * Skrip DOM diporting dari muse-desk (MIT) electron/theater.ts &
 * activityMonitor.ts. Selector dipertahankan persis; ditambah varian
 * aria-label bahasa Indonesia untuk composer/tombol kirim.
 */
object DomScripts {

    private fun q(text: String): String = JSONObject.quote(text)

    private const val FIND_COMPOSER = """
        function findComposer() {
          const exact = document.querySelector(
            'textarea[aria-label="消息"], textarea[aria-label="Message"], textarea[aria-label="Pesan"]'
          );
          const usable = (el) => {
            if (!el) return false;
            const r = el.getBoundingClientRect();
            const s = getComputedStyle(el);
            return r.width > 40 && r.height > 16 && s.display !== 'none' && s.visibility !== 'hidden';
          };
          if (usable(exact)) return exact;
          const candidates = Array.from(document.querySelectorAll(
            'textarea, [contenteditable="true"], input[type="text"], input:not([type])'
          )).filter((el) => usable(el) && el.getBoundingClientRect().top >= window.innerHeight * 0.45);
          candidates.sort((a, b) =>
            b.getBoundingClientRect().bottom - a.getBoundingClientRect().bottom);
          return candidates[0] || null;
        }
        function composerText(el) {
          if (!el) return '';
          return ('value' in el ? el.value : (el.innerText || el.textContent || '')) || '';
        }
    """

    val hasComposer: String = """
        (() => { $FIND_COMPOSER return !!findComposer(); })()
    """.trimIndent()

    /** Diagnostik halaman kosong; dibaca oleh `PageHealth.parse`. */
    val pageHealth: String = """
        (() => {
          $FIND_COMPOSER
          const body = document.body;
          const vw = window.innerWidth, vh = window.innerHeight;
          let visibleContent = 0, visibleMedia = 0, elements = 0;
          if (body) {
            const all = body.querySelectorAll('*');
            elements = all.length;
            const limit = Math.min(all.length, 3000);
            for (let i = 0; i < limit && visibleContent < 20; i++) {
              const el = all[i];
              const control = /^(INPUT|TEXTAREA|BUTTON|SELECT)$/.test(el.tagName);
              const media = /^(IMG|CANVAS|VIDEO|IFRAME|svg)$/.test(el.tagName);
              let text = false;
              if (!control && !media) {
                if (/^(SCRIPT|STYLE|NOSCRIPT|TEMPLATE)$/.test(el.tagName)) continue;
                for (const n of el.childNodes) {
                  if (n.nodeType === 3 && n.data.trim()) { text = true; break; }
                }
                if (!text) continue;
              }
              const r = el.getBoundingClientRect();
              if (r.width < 2 || r.height < 2 || r.bottom <= 0 || r.right <= 0 ||
                  r.top >= vh || r.left >= vw) continue;
              const shown = el.checkVisibility
                ? el.checkVisibility({ opacityProperty: true, visibilityProperty: true,
                    checkOpacity: true, checkVisibilityCSS: true })
                : getComputedStyle(el).visibility !== 'hidden';
              if (!shown) continue;
              if (media) visibleMedia++; else visibleContent++;
            }
          }
          return JSON.stringify({
            readyState: document.readyState,
            title: (document.title || '').slice(0, 80),
            textLength: body ? (body.innerText || '').trim().length : 0,
            elements, visibleContent, visibleMedia,
            hasComposer: !!findComposer(),
            viewportWidth: Math.round(vw), viewportHeight: Math.round(vh),
            serviceWorker: !!(navigator.serviceWorker && navigator.serviceWorker.controller)
          });
        })()
    """.trimIndent()

    /** Buang service worker + Cache Storage basi. Cookie/login tidak disentuh. */
    val purgeWebCaches: String = """
        (() => {
          try {
            if (navigator.serviceWorker) navigator.serviceWorker.getRegistrations()
              .then((list) => list.forEach((r) => r.unregister())).catch(() => {});
          } catch (e) {}
          try {
            if (window.caches) caches.keys()
              .then((keys) => keys.forEach((k) => caches.delete(k))).catch(() => {});
          } catch (e) {}
          return true;
        })()
    """.trimIndent()

    val composerNonEmpty: String = """
        (() => { $FIND_COMPOSER return composerText(findComposer()).trim().length > 0; })()
    """.trimIndent()

    fun setComposer(text: String): String = """
        (() => {
          $FIND_COMPOSER
          const TEXT = ${q(text)};
          const el = findComposer();
          if (!el) return false;
          el.focus(); el.click();
          if (el.tagName === 'TEXTAREA' || el.tagName === 'INPUT') {
            const proto = el.tagName === 'TEXTAREA'
              ? window.HTMLTextAreaElement.prototype : window.HTMLInputElement.prototype;
            const setter = Object.getOwnPropertyDescriptor(proto, 'value').set;
            setter.call(el, TEXT);
            el.dispatchEvent(new InputEvent('input', {bubbles: true, inputType: 'insertText', data: TEXT}));
            el.dispatchEvent(new Event('change', {bubbles: true}));
          } else {
            const sel = window.getSelection();
            const range = document.createRange();
            range.selectNodeContents(el);
            sel.removeAllRanges(); sel.addRange(range);
            document.execCommand('insertText', false, TEXT);
            if (!composerText(el).trim()) {
              el.textContent = TEXT;
              el.dispatchEvent(new InputEvent('input', {bubbles: true, inputType: 'insertText', data: TEXT}));
            }
          }
          return composerText(el).trim().length > 0;
        })()
    """.trimIndent()

    val clickSend: String = """
        (() => {
          $FIND_COMPOSER
          const NON_SEND_RE = /语音|voice|mic|microphone|附加|attach|upload|上传|stop|停止|pause|暂停|lampirkan|unggah|berhenti|jeda/i;
          const EXPLICIT_SEND_RE = /发送|send|submit|提交|kirim/i;
          const composer = findComposer();
          if (!composer) return false;
          if (!composerText(composer).trim()) return true;
          let node = composer;
          for (let depth = 0; depth < 5 && node; depth++) {
            const buttons = Array.from(node.querySelectorAll('button, [role="button"]'));
            const rect = node.getBoundingClientRect();
            const candidates = buttons.filter((b) => {
              const r = b.getBoundingClientRect();
              const s = getComputedStyle(b);
              if (r.width < 8 || r.height < 8 || s.display === 'none' || s.visibility === 'hidden') return false;
              if (b.disabled || b.getAttribute('aria-disabled') === 'true') return false;
              const meta = [b.getAttribute('aria-label') || '', b.title || '',
                b.getAttribute('data-testid') || '', b.innerText || ''].join(' ');
              if (NON_SEND_RE.test(meta)) return false;
              return r.left >= rect.left + rect.width * 0.4;
            }).map((b) => {
              const meta = [b.getAttribute('aria-label') || '', b.title || '',
                b.getAttribute('data-testid') || '', b.innerText || ''].join(' ');
              return { b, explicit: EXPLICIT_SEND_RE.test(meta), right: b.getBoundingClientRect().right };
            });
            if (candidates.length) {
              candidates.sort((a, b2) =>
                (b2.explicit - a.explicit) || (b2.right - a.right));
              candidates[0].b.click();
              return true;
            }
            node = node.parentElement;
          }
          return false;
        })()
    """.trimIndent()

    val dispatchEnter: String = """
        (() => {
          $FIND_COMPOSER
          const el = findComposer();
          if (!el) return false;
          el.focus();
          for (const type of ['keydown', 'keypress', 'keyup']) {
            el.dispatchEvent(new KeyboardEvent(type, {
              key: 'Enter', code: 'Enter', keyCode: 13, which: 13, bubbles: true
            }));
          }
          return true;
        })()
    """.trimIndent()

    /**
     * Muse menyisipkan label untuk pembaca layar ("Anda:", "Muse:", nama akun) di dalam
     * gelembung. Label itu tersembunyi di layar tapi ikut terbaca lewat innerText; yang dibuang
     * hanya label tersembunyi, tulisan yang memang terlihat tidak pernah disentuh.
     */
    private const val SENDER = """
        function screenReaderOnly(from, stop) {
          for (let el = from; el && el !== stop && el !== document.body; el = el.parentElement) {
            if (/(^|\s)(sr-only|visually-hidden|visuallyhidden|screen-reader)/i.test(el.getAttribute('class') || '')) return true;
            const s = getComputedStyle(el);
            const clipped = (s.clip && s.clip !== 'auto') || (s.clipPath && s.clipPath !== 'none');
            const r = el.getBoundingClientRect();
            if (s.position === 'absolute' && (clipped || (r.width <= 2 && r.height <= 2))) return true;
          }
          return false;
        }
        function bubbleText(el) {
          const text = (el.innerText || el.textContent || '').trim();
          const walker = document.createTreeWalker(el, NodeFilter.SHOW_TEXT);
          let node;
          while ((node = walker.nextNode()) && !node.data.trim()) {}
          // Namanya dan titik duanya bisa berada di elemen terpisah: periksa sampai ke atas.
          for (let box = node && node.parentElement; box && box !== el; box = box.parentElement) {
            const label = (box.textContent || '').trim();
            if (label.length > 60) break;
            if (/[:：]$/.test(label) && text.startsWith(label) && screenReaderOnly(box, el))
              return text.slice(label.length).trim();
          }
          return text;
        }
    """

    fun extractLastReply(maxLength: Int = 1500): String = """
        (() => {
          $SENDER
          const MAX_LEN = Math.max(200, Math.floor($maxLength));
          const SKIP_RE = /^(聊天|通话|邀请|旁聊|新旁聊|主聊天|消息|搜索|分享我的新形象|我换新形象啦|已连接|未连接|连接中|选项\d+|\d{1,2}:\d{2})${'$'}/i;
          const visible = (el) => {
            const r = el.getBoundingClientRect();
            const s = getComputedStyle(el);
            return r.width >= 12 && r.height >= 12 && s.display !== 'none' && s.visibility !== 'hidden';
          };
          const clean = (t) => (t || '').replace(/\s+\n/g, '\n').trim();
          let nodes = Array.from(document.querySelectorAll('[class*="hatch-agent-bubble-bg"]'))
            .filter((el) => el.tagName !== 'BUTTON' && visible(el) && !el.querySelector('textarea, input'));
          if (!nodes.length) {
            nodes = Array.from(document.querySelectorAll(
              '[data-message-author-role="assistant"], message-content, .ds-markdown'
            )).filter(visible);
          }
          const texts = nodes.map((el) => ({
            text: clean(bubbleText(el)),
            bottom: el.getBoundingClientRect().bottom
          })).filter((x) => x.text && !SKIP_RE.test(x.text));
          if (!texts.length) return null;
          texts.sort((a, b) => b.bottom - a.bottom);
          const text = texts[0].text;
          return text.length > MAX_LEN ? text.slice(0, MAX_LEN) + '…' : text;
        })()
    """.trimIndent()

    /** Pesan yang sedang tampil di halaman, urut dari atas: {role, text, media, top}. */
    private const val CONVERSATION = """
        $SENDER
        function conversation() {
          const visible = (el) => {
            const r = el.getBoundingClientRect();
            return r.width >= 12 && r.height >= 12;
          };
          const mediaIn = (el) => Array.from(el.querySelectorAll('img, video, canvas, audio'))
            .filter((m) => m.tagName === 'AUDIO' || m.getBoundingClientRect().width >= 48).length;
          let out = [];
          const muse = Array.from(document.querySelectorAll(
            '[class*="hatch-chat-groupable-bubble"], [class*="hatch-agent-bubble-bg"]'
          )).filter(visible);
          if (muse.length) {
            const colRight = Math.max(...muse.map((el) => el.getBoundingClientRect().right));
            const colLeft = Math.min(...muse.map((el) => el.getBoundingClientRect().left));
            const colWidth = Math.max(1, colRight - colLeft);
            const agents = muse.some((el) => (el.className || '').includes('hatch-agent-bubble-bg') ||
              !!el.querySelector('[class*="hatch-agent-bubble-bg"]'));
            // Belum ada balasan Muse sebagai pembanding: ukur terhadap kolom di sekelilingnya.
            const alone = (el, r) => {
              for (let box = el.parentElement; box; box = box.parentElement) {
                const b = box.getBoundingClientRect();
                if (b.width > r.width * 1.25) return b.right - r.right < (r.left - b.left) - 14;
              }
              return false;
            };
            out = muse.map((el) => {
              const r = el.getBoundingClientRect();
              const isAssistant = (el.className || '').includes('hatch-agent-bubble-bg') ||
                !!el.querySelector('[class*="hatch-agent-bubble-bg"]');
              const rightAligned = agents ? (colRight - r.right) < (r.left - colLeft) - 14 &&
                r.left > colLeft + colWidth * 0.16 : alone(el, r);
              return {
                el, role: isAssistant ? 'assistant' : (rightAligned ? 'user' : 'assistant'),
                text: bubbleText(el),
                media: mediaIn(el),
                top: r.top + window.scrollY
              };
            });
          } else {
            const roleNodes = Array.from(document.querySelectorAll('[data-message-author-role]'))
              .filter(visible);
            if (roleNodes.length) {
              out = roleNodes.map((el) => ({
                el,
                role: el.getAttribute('data-message-author-role') === 'user' ? 'user' : 'assistant',
                text: bubbleText(el),
                top: el.getBoundingClientRect().top + window.scrollY
              }));
            } else {
              const gemini = Array.from(document.querySelectorAll('user-query, message-content'))
                .filter(visible);
              out = gemini.map((el) => ({
                el,
                role: el.tagName === 'USER-QUERY' ? 'user' : 'assistant',
                text: bubbleText(el),
                top: el.getBoundingClientRect().top + window.scrollY
              }));
            }
          }
          out = out.filter((m) => m.text || m.media);
          // Gelembung dan pembungkusnya sama-sama cocok selector: cukup pembungkusnya. Hanya yang
          // benar-benar bersarang; "oi" dari user bukan duplikat balasan "oi, sini bro".
          out = out.filter((m) => !out.some((other) => other !== m &&
            other.el.contains(m.el) && other.text.includes(m.text)));
          out.sort((a, b) => a.top - b.top);
          return out;
        }
    """

    private const val STOP_BUTTON = """
        function stopVisible() {
          for (const el of document.querySelectorAll(
            'button[aria-label*="停止"], button[aria-label*="Stop"], button[aria-label*="Berhenti"], ' +
            'button[title*="停止"], button[title*="Stop"], button[data-testid*="stop"], [data-testid="stop-button"]'
          )) if (el.offsetParent !== null && !el.disabled) return true;
          return false;
        }
    """

    fun extractConversation(maxMessages: Int = 6): String = """
        (() => {
          $CONVERSATION
          const MAX_MSGS = Math.min(20, Math.max(1, Math.floor($maxMessages)));
          return JSON.stringify(conversation().filter((m) => m.text).slice(-MAX_MSGS)
            .map((m) => ({role: m.role, text: m.text})));
        })()
    """.trimIndent()

    // ---- Chat native: halaman jadi mesin di belakang layar ----

    /*
     * Pola tautan obrolan, label laci, dan tombol obrolan baru mengacu pada muse-switcher
     * (MIT, lihat LICENSE-muse-switcher), ditambah label bahasa Indonesia.
     */
    private const val THREADS = """
        const THREAD_PATH = /^\/(?:c|chat|thread|s)\/(?!(?:new|new-chat|new_chat|create|draft|undefined|null)${'$'})[^\/]+${'$'}/i;
        const clean1 = (t) => (t || '').replace(/\s+/g, ' ').trim();
        const labels = (el) => [
          clean1((el.innerText || '').split('\n')[0]),
          clean1(el.getAttribute('aria-label') || el.getAttribute('title'))
        ].map((t) => t.replace(/^[+＋]\s*/, ''));
        const seen = (el) => {
          const r = el.getBoundingClientRect();
          const s = getComputedStyle(el);
          return r.width >= 14 && r.height >= 14 && s.display !== 'none' && s.visibility !== 'hidden';
        };
        const clickables = () => Array.from(document.querySelectorAll(
          'button, a, [role="button"], [role="tab"], [role="menuitem"], summary, div[tabindex="0"]'
        )).filter((el) => seen(el) && !el.disabled && el.getAttribute('aria-disabled') !== 'true');
        const pathOf = (a) => {
          try {
            const u = new URL(a.getAttribute('href') || '', location.href);
            return u.origin === location.origin ? (u.pathname.replace(/\/+${'$'}/, '') || '/') : '';
          } catch (e) { return ''; }
        };
        const here = () => location.pathname.replace(/\/+${'$'}/, '') || '/';
        const press = (el) => {
          const r = el.getBoundingClientRect();
          const base = { bubbles: true, cancelable: true, view: window, button: 0,
            clientX: r.left + r.width / 2, clientY: r.top + r.height / 2 };
          for (const [type, down] of [['pointerdown', 1], ['mousedown', 1], ['pointerup', 0], ['mouseup', 0]]) {
            try {
              const Kind = type.startsWith('pointer') ? PointerEvent : MouseEvent;
              el.dispatchEvent(new Kind(type, { ...base, buttons: down, pointerId: 1, pointerType: 'mouse', isPrimary: true }));
            } catch (e) {}
          }
          el.click();
        };
        const threads = () => {
          const found = new Map();
          for (const a of document.querySelectorAll('a[href]')) {
            const path = pathOf(a);
            if (!THREAD_PATH.test(path) || found.has(path)) continue;
            const title = labels(a).find(Boolean) || clean1(a.textContent);
            if (title) found.set(path, title.slice(0, 72));
          }
          return Array.from(found, ([path, title]) => ({ path, title })).slice(0, 60);
        };
    """

    /**
     * Keadaan chat untuk layar native. [known] adalah sidik jari hasil sebelumnya; bila isinya
     * sama, yang dikembalikan string kosong supaya percakapan panjang tidak dikirim terus.
     */
    fun chatProbe(known: String): String = """
        (() => {
          $FIND_COMPOSER
          $CONVERSATION
          $STOP_BUTTON
          $THREADS
          const json = JSON.stringify({
            composer: !!findComposer(), stop: stopVisible(), path: here(), threads: threads(),
            messages: conversation().slice(-80)
              .map((m) => ({ role: m.role, text: m.text.slice(0, 20000), media: m.media || 0 }))
          });
          let hash = 5381;
          for (let i = 0; i < json.length; i++) hash = (hash * 33 + json.charCodeAt(i)) | 0;
          const mark = json.length + ':' + hash;
          return mark === ${q(known)} ? '' : mark + '\n' + json;
        })()
    """.trimIndent()

    /** Buka laci daftar obrolan supaya tautannya ada di DOM. Tidak pernah menekan "obrolan baru". */
    val openThreadList: String = """
        (() => {
          $THREADS
          const entries = [
            /^(?:副聊天室選項|副聊天室选项|旁聊選項|旁聊选项|side\s*chat\s*options?|opsi obrolan sampingan)${'$'}/i,
            /^(?:副聊天室|旁聊|全部旁聊|全部副聊天室|side\s*chats?|threads?|obrolan sampingan|chat sampingan)${'$'}/i,
            /^(?:聊天室|chats?|obrolan)${'$'}/i
          ];
          if (threads().length) return true;
          const all = clickables();
          for (const re of entries) {
            const el = all.find((x) => labels(x).some((t) => re.test(t)));
            if (el) { if (el.getAttribute('aria-expanded') !== 'true') press(el); return true; }
          }
          return false;
        })()
    """.trimIndent()

    fun openThread(path: String): String = """
        (() => {
          $THREADS
          const path = ${q(path)};
          if (here() === path) return true;
          const link = Array.from(document.querySelectorAll('a[href]')).filter((a) => pathOf(a) === path)
            .sort((a, b) => seen(b) - seen(a))[0];
          if (link) press(link); else location.assign(path);
          return true;
        })()
    """.trimIndent()

    val newThread: String = """
        (() => {
          $THREADS
          const side = /^(?:(?:新建|建立|新增|开始|開始|开启|開啟|创建|創建|开|開)\s*新?(?:副聊天室|旁聊)|新(?:副聊天室|旁聊)|(?:new|create|start|open)\s+side\s+(?:chat|conversation|thread)|(?:obrolan|chat)\s+sampingan\s+baru)\s*[+＋›>]?${'$'}/i;
          const plain = /^(?:(?:新建|建立|新增|开始|開始|创建|創建)\s*新?(?:对话|對話|聊天)|新(?:对话|對話|聊天)|(?:new|create|start)\s+(?:chat|conversation|thread)|(?:obrolan|chat)\s+baru)\s*[+＋›>]?${'$'}/i;
          const all = clickables();
          for (const re of [side, plain]) {
            const el = all.find((x) => labels(x).some((t) => re.test(t)));
            if (el) { press(el); return true; }
          }
          return false;
        })()
    """.trimIndent()

    /**
     * Tanya server lewat halaman akun sendiri apakah sesinya masih hidup (endpoint yang sama
     * dengan cek token). Yang dibaca aplikasi hanya kode HTTP-nya, lewat [sessionProbeResult].
     */
    val sessionProbe: String = """
        (() => {
          if (!/(^|\.)muse\.ai$/.test(location.hostname)) return false;
          window.__museDeskSession = '';
          fetch('/api/hatch/invite', {
            credentials: 'same-origin', cache: 'no-store', redirect: 'manual',
            headers: { 'Accept': 'application/json', 'Content-Type': 'application/json' }
          }).then((r) => { window.__museDeskSession = String(r.status); })
            .catch(() => { window.__museDeskSession = '0'; });
          return true;
        })()
    """.trimIndent()

    /** Kode referral lewat halaman akunnya sendiri; dibaca lewat [invitePageResult]. */
    val invitePage: String = """
        (() => {
          if (!/(^|\.)muse\.ai$/.test(location.hostname)) return false;
          window.__museDeskInvite = '';
          fetch('/api/hatch/invite', {
            credentials: 'same-origin', cache: 'no-store', redirect: 'manual', headers: { 'Accept': 'application/json' }
          }).then(async (r) => {
            const body = r.status === 200 ? await r.json() : {};
            let code = String(body.code || '');
            if (r.status === 200 && !code && body.invite_state !== 'EXHAUSTED') {
              const p = await fetch('/api/hatch/invite', {
                method: 'POST', credentials: 'same-origin', cache: 'no-store',
                redirect: 'manual', headers: { 'Accept': 'application/json', 'Content-Type': 'application/json' }, body: ''
              });
              const pb = p.status === 200 ? await p.json() : {};
              code = String(pb.code || '');
              window.__museDeskInvite = p.status + ':' + code;
              return;
            }
            window.__museDeskInvite = r.status + ':' + code;
          }).catch(() => { window.__museDeskInvite = '0:'; });
          return true;
        })()
    """.trimIndent()

    val invitePageResult: String = """window.__museDeskInvite || ''"""

    val sessionProbeResult: String = """window.__museDeskSession || ''"""

    val activityProbe: String = """
        (() => {
          $STOP_BUTTON
          $SENDER
          const hasStopButton = stopVisible();
          const bubbleGroups = [
            '[class*="hatch-agent-bubble-bg"]:not(button)',
            '[data-message-author-role="assistant"]',
            'message-content',
            '.ds-markdown'
          ];
          let nodes = [];
          for (const sel of bubbleGroups) {
            nodes = Array.from(document.querySelectorAll(sel));
            if (nodes.length) break;
          }
          let lastText = '';
          for (let i = nodes.length - 1; i >= 0; i--) {
            const t = bubbleText(nodes[i]);
            if (t) { lastText = t; break; }
          }
          return JSON.stringify({
            hasStopButton,
            assistantCount: nodes.length,
            lastReplyHash: lastText ? lastText.length + ':' + lastText.slice(-64) : '',
            lastReplyPreview: lastText.replace(/\s+/g, ' ').slice(0, 90),
            url: location.href
          });
        })()
    """.trimIndent()

    /**
     * Nama/avatar + scheduled tasks, diporting dari muse-desk profileSync.ts:
     * layout exact (tombol aria-label), panel status, header; fallback situs
     * kustom dari title + favicon. Avatar digambar ke canvas 128px bila bisa.
     */
    val profileProbe: String = """
        (() => {
          $SENDER
          const BLACKLIST = /^(anda|kamu|you|你|您|muse|home|settings|login|chat|chats|menu|search|profile|account|已连接|未连接|连接中|在线|离线|聊天|设置|搜索|整理邮件|obrolan|percakapan|beranda|cari|pengaturan|setelan|profil|akun|masuk|keluar|baru|new|chat baru|obrolan baru|new chat|undang|invite|aktivitas|activity|notifikasi|notifications)$/i;
          const STATUS = /^[\s•·●]*(?:$STATUS_TIME|$STATUS_ACTIVITY|$STATUS_STATE)(?:\s*[·•|,–-]\s*(?:$STATUS_TIME|$STATUS_ACTIVITY|$STATUS_STATE))*[\s.…]*$/i;
          // Label tombol berupa perintah, bukan nama.
          const ACTION = /^(?:buka|tutup|lihat|kelola|ubah|ganti|tampilkan|ke|open|close|view|show|manage|edit|change|switch|toggle|go to)\s/i;
          const validName = (t) => {
            const name = (t || '').replace(/\s+/g, ' ').trim();
            if (!name || name.length > 28) return '';
            // Label pengirim ("Anda:") dan judul bagian bukan nama orang.
            if (BLACKLIST.test(name) || STATUS.test(name) || /[:：]$/.test(name)) return '';
            if (/[，。！？!?]/.test(name)) return '';
            if (/^https?:\/\//i.test(name)) return '';
            if (/^\d+$/.test(name)) return '';
            return name;
          };
          const visible = (el) => {
            const r = el.getBoundingClientRect();
            const s = getComputedStyle(el);
            return r.width > 0 && r.height > 0 && s.display !== 'none' && s.visibility !== 'hidden';
          };
          const mediaOf = (root) => Array.from(root.querySelectorAll(
            'img, canvas, video, [style*="background-image"]'
          )).filter((el) => {
            if (!visible(el)) return false;
            const r = el.getBoundingClientRect();
            const ratio = r.width / Math.max(1, r.height);
            if (ratio < 0.7 || ratio > 1.4) return false;
            const sig = (el.src || '') + ' ' + (el.className || '');
            return !/favicon|brand-logo|site-logo|wordmark|qr-code|qrcode/i.test(sig);
          });
          const capture = (el) => {
            if (!el) return { avatarDataUrl: '', avatarUrl: '' };
            try {
              if (el.tagName === 'IMG' || el.tagName === 'CANVAS' || el.tagName === 'VIDEO') {
                const canvas = document.createElement('canvas');
                canvas.width = 128; canvas.height = 128;
                const ctx = canvas.getContext('2d');
                const sw = el.naturalWidth || el.videoWidth || el.width || 128;
                const sh = el.naturalHeight || el.videoHeight || el.height || 128;
                const side = Math.min(sw, sh);
                ctx.drawImage(el, (sw - side) / 2, (sh - side) / 2, side, side, 0, 0, 128, 128);
                return { avatarDataUrl: canvas.toDataURL('image/jpeg', 0.9), avatarUrl: el.src || '' };
              }
            } catch (e) { /* canvas tainted: pakai URL */ }
            const bg = getComputedStyle(el).backgroundImage || '';
            const match = bg.match(/url\(["']?(.*?)["']?\)/);
            return { avatarDataUrl: '', avatarUrl: el.src || (match ? match[1] : '') };
          };

          let name = '';
          let trusted = false;
          let media = null;
          const BUBBLE = '[class*="hatch-chat-groupable-bubble"], [class*="hatch-agent-bubble-bg"], [data-message-author-role]';

          // Layout 0: tombol profil ber-aria-label di area atas.
          for (const btn of document.querySelectorAll('[role="button"][aria-label], button[aria-label]')) {
            const r = btn.getBoundingClientRect();
            if (r.top > 140 || !visible(btn)) continue;
            const candidate = validName(btn.getAttribute('aria-label'));
            if (!candidate || ACTION.test(candidate)) continue;
            const found = mediaOf(btn).filter((el) => {
              const mr = el.getBoundingClientRect();
              return mr.width >= 24 && mr.width <= 120;
            });
            if (found.length) { name = candidate; trusted = true; media = found[0]; break; }
          }

          // Paling pasti: label pembaca layar di balon jawaban ("BOZ:"), yang memang nama Muse-nya.
          const labels = {};
          for (const bubble of document.querySelectorAll('[class*="hatch-agent-bubble-bg"]')) {
            const box = bubble.closest('[class*="hatch-chat-groupable-bubble"]') || bubble;
            const words = document.createTreeWalker(box, NodeFilter.SHOW_TEXT);
            let first;
            while ((first = words.nextNode()) && !first.data.trim()) {}
            if (!first || !/[:：]\s*$/.test(first.data) || !screenReaderOnly(first.parentElement, box)) continue;
            const label = validName(first.data.replace(/\s*[:：]\s*$/, ''));
            if (label) labels[label] = (labels[label] || 0) + 1;
          }
          const spoken = Object.keys(labels).sort((a, b) => labels[b] - labels[a])[0];
          if (spoken) { name = spoken; trusted = true; }

          // Layout B: media melingkar di header + teks nama di dekatnya.
          if (!media) {
            const candidates = mediaOf(document.body).filter((el) => {
              const r = el.getBoundingClientRect();
              return r.top <= 130 && r.width >= 28 && r.width <= 110;
            }).sort((a, b) => a.getBoundingClientRect().top - b.getBoundingClientRect().top);
            if (candidates.length) {
              media = candidates[0];
              const mr = media.getBoundingClientRect();
              const texts = [];
              const walker = document.createTreeWalker(document.body, NodeFilter.SHOW_TEXT);
              let node;
              while ((node = walker.nextNode())) {
                const t = validName(node.textContent);
                if (!t) continue;
                // Isi chat yang tergulir ke dekat avatar bukan nama akun.
                if (node.parentElement.closest(BUBBLE) || screenReaderOnly(node.parentElement, null)) continue;
                const range = document.createRange();
                range.selectNodeContents(node);
                const r = range.getBoundingClientRect();
                if (r.top > 170 || r.width === 0) continue;
                const dy = r.top - mr.bottom;
                const dx = Math.abs((r.left + r.width / 2) - (mr.left + mr.width / 2));
                if (dy >= -8 && dy <= 52 && dx <= 140) texts.push({ t, score: dy + dx * 0.5 });
              }
              texts.sort((a, b) => a.score - b.score);
              // Tebakan dari posisi: hanya mengisi nama yang masih kosong, tidak pernah menimpa.
              if (texts.length && !name) name = texts[0].t;
            }
          }

          // Scheduled tasks (panel kanan / daftar tugas).
          const tasks = [];
          const HEADER_RE = /^(\d+\s*项预定任务|预定任务|Scheduled\s*tasks?|Tugas terjadwal|Jadwal tugas)$/i;
          const TIME_RE = /(明天|今天|后天|周[一二三四五六日天]|\d{1,2}:\d{2}|\d+月\d+日|AM|PM|besok|hari ini|senin|selasa|rabu|kamis|jumat|sabtu|minggu)/i;
          const FREQ_RE = /^(每日|每天|每周|每月|一次|工作日|Daily|Weekly|Monthly|Once|Harian|Mingguan|Bulanan|Sekali)$/i;
          const walker2 = document.createTreeWalker(document.body, NodeFilter.SHOW_TEXT);
          let headerEl = null;
          let n2;
          while ((n2 = walker2.nextNode())) {
            if (HEADER_RE.test((n2.textContent || '').trim())) {
              headerEl = n2.parentElement;
              break;
            }
          }
          if (headerEl) {
            let panel = headerEl;
            for (let i = 0; i < 4 && panel.parentElement; i++) {
              const r = panel.getBoundingClientRect();
              if (r.height >= 120 && r.width <= 560) break;
              panel = panel.parentElement;
            }
            const headerBottom = headerEl.getBoundingClientRect().bottom;
            const lines = (panel.innerText || '').split('\n')
              .map((l) => l.trim()).filter(Boolean);
            let current = null;
            for (const line of lines) {
              if (HEADER_RE.test(line)) continue;
              if (/^(查看所有预定任务|今天|Today|Lihat semua.*)$/i.test(line) && tasks.length) break;
              if (FREQ_RE.test(line)) {
                if (current) current.frequency = line;
                continue;
              }
              if (TIME_RE.test(line) && line.length <= 40 && current && !current.timeText) {
                current.timeText = line;
                continue;
              }
              if (line.length >= 2 && line.length <= 80) {
                current = { title: line, timeText: '', frequency: '' };
                tasks.push(current);
                if (tasks.length >= 12) break;
              }
            }
          }

          const shot = capture(media);
          // Fallback situs kustom: favicon + title.
          if (!shot.avatarDataUrl && !shot.avatarUrl) {
            const icon = document.querySelector(
              'link[rel="apple-touch-icon"], link[rel="apple-touch-icon-precomposed"], link[rel~="icon"], link[rel="shortcut icon"]'
            );
            shot.avatarUrl = icon ? icon.href : (location.origin + '/favicon.ico');
          }
          return JSON.stringify({
            name,
            trusted,
            avatarDataUrl: shot.avatarDataUrl || '',
            avatarUrl: shot.avatarUrl || '',
            tasks: tasks.filter((t) => t.title)
          });
        })()
    """.trimIndent()
}
