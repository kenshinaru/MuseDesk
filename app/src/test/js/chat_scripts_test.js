// Uji skrip chat native di dom/DomScripts.kt pada DOM tiruan.
// Jalankan: npm i --prefix /tmp/domtest jsdom@24 && NODE_PATH=/tmp/domtest/node_modules node app/src/test/js/chat_scripts_test.js
const fs = require('fs'), path = require('path'), assert = require('assert');
const { JSDOM } = require('jsdom');
const kt = fs.readFileSync(path.join(__dirname, '../../main/java/app/musedesk/dom/DomScripts.kt'), 'utf8');

const names = fs.readFileSync(path.join(__dirname, '../../main/java/app/musedesk/data/AccountName.kt'), 'utf8');

const raw = {};
for (const m of names.matchAll(/const val (\w+) = """(.*?)"""/g)) raw[m[1]] = m[2];
for (const m of kt.matchAll(/va[lr] (\w+)(?:: String)? = """([\s\S]*?)"""/g)) raw[m[1]] = m[2];
for (const m of kt.matchAll(/fun (\w+)\([^)]*\): String = """([\s\S]*?)"""/g)) raw[m[1]] = m[2];
const script = (name, args = {}) => raw[name].replace(/\$\{'\$'\}|\$\{q\((\w+)\)\}|\$(\w+)/g, (all, quoted, ref) =>
  all === "${'$'}" ? '$' : quoted ? JSON.stringify(args[quoted]) : ref in args ? args[ref] : script(ref, args));

function page(html, url = 'https://muse.ai/') {
  const dom = new JSDOM(html, { url, runScripts: 'outside-only', pretendToBeVisual: true });
  const w = dom.window;
  w.innerHeight = 800;
  // data-r="kiri,atas,lebar,tinggi"; turunan tanpa ukuran memakai ukuran induknya.
  w.Element.prototype.getBoundingClientRect = function () {
    const el = this.closest('[data-r]');
    const [x, y, width, height] = el ? el.dataset.r.split(',').map(Number) : [0, 0, 0, 0];
    return { left: x, top: y, width, height, right: x + width, bottom: y + height };
  };
  Object.defineProperty(w.HTMLElement.prototype, 'innerText', { get() { return this.textContent; } });
  Object.defineProperty(w.HTMLElement.prototype, 'offsetParent', { get() { return this.closest('[hidden]') ? null : this.parentElement; } });
  w.clicks = [];
  w.document.addEventListener('click', (e) => { w.clicks.push(e.target.textContent.trim()); e.preventDefault(); });
  w.run = (name, args) => w.eval(script(name, args));
  w.probe = () => { const out = w.run('chatProbe', { known: '' }); return JSON.parse(out.slice(out.indexOf('\n') + 1)); };
  return w;
}
let count = 0;
const test = (name, body) => { body(); count++; console.log('ok', name); };

const CHAT = `
  <nav hidden><a href="/c/abc" data-r="0,0,0,0">Resep   masak</a><a href="/thread/new">Baru</a><a href="/settings">Setelan</a>
    <a href="https://lain.example/c/zzz">Luar</a><a href="/c/abc/">Resep dobel</a></nav>
  <div class="hatch-chat-groupable-bubble u" data-r="200,10,180,40">halo</div>
  <div class="hatch-chat-groupable-bubble" data-r="10,60,300,40"><div class="x hatch-agent-bubble-bg" data-r="10,60,300,40">hai juga</div></div>
  <div class="hatch-chat-groupable-bubble u" data-r="200,110,180,40">gambar dong</div>
  <div class="hatch-agent-bubble-bg" data-r="10,160,300,200"><img data-r="10,160,280,180"><img data-r="0,0,16,16"></div>
  <textarea aria-label="Message" data-r="10,700,300,40"></textarea>`;

test('membaca pesan, peran, media, tautan obrolan', () => {
  const p = page(CHAT).probe();
  assert.deepStrictEqual(p.messages, [
    { role: 'user', text: 'halo', media: 0 }, { role: 'assistant', text: 'hai juga', media: 0 },
    { role: 'user', text: 'gambar dong', media: 0 }, { role: 'assistant', text: '', media: 1 }]);
  assert.deepStrictEqual(p.threads, [{ path: '/c/abc', title: 'Resep masak' }]);
  assert.strictEqual(p.composer, true); assert.strictEqual(p.stop, false); assert.strictEqual(p.path, '/');
});
test('pesan pendek user yang terkutip di balasan tidak dibuang', () => {
  const muse = (y, t) => `<div class="hatch-chat-groupable-bubble" data-r="10,${y},300,40"><div class="hatch-agent-bubble-bg" data-r="10,${y},300,40">${t}</div></div>`;
  const user = (y, t) => `<div class="hatch-chat-groupable-bubble" data-r="280,${y},100,40">${t}</div>`;
  // Urutan di DOM sengaja diacak: yang menentukan letaknya di layar.
  const p = page('<main data-r="0,0,392,700">' + muse(160, '[BOZ] oi, sini bro.') + user(10, 'halo') + muse(60, '[BOZ] halo bro, ada apa?') +
    user(110, 'oi') + user(210, 'oi') + '</main>').probe();
  assert.deepStrictEqual(p.messages.map((m) => m.role[0] + ':' + m.text),
    ['u:halo', 'a:[BOZ] halo bro, ada apa?', 'u:oi', 'a:[BOZ] oi, sini bro.', 'u:oi']);
  // Pesan pertama di obrolan baru, belum ada balasan sebagai pembanding.
  const first = page('<main data-r="0,0,392,700">' + user(10, 'halo') + '</main>').probe();
  assert.deepStrictEqual(first.messages, [{ role: 'user', text: 'halo', media: 0 }]);
});
test('halaman tidak berubah = string kosong', () => {
  const w = page(CHAT);
  const mark = w.run('chatProbe', { known: '' }).split('\n')[0];
  assert.strictEqual(w.run('chatProbe', { known: mark }), '');
  w.document.querySelector('.u').textContent = 'beda';
  assert.notStrictEqual(w.run('chatProbe', { known: mark }), '');
});
test('halaman login: tanpa composer dan pesan', () => {
  const p = page('<h1>Log in</h1><button data-r="10,300,200,40">Continue</button>').probe();
  assert.deepStrictEqual([p.composer, p.messages, p.threads], [false, [], []]);
});
test('label pembaca layar dibuang, tulisan user tidak', () => {
  const HIDE = 'style="position:absolute;width:1px;height:1px;clip:rect(0,0,0,0)" data-r="0,0,1,1"';
  const w = page(`
    <div class="hatch-chat-groupable-bubble" data-r="200,10,180,40"><span ${HIDE}><b>Anda</b>:</span><p>hapus aja</p></div>
    <div class="hatch-chat-groupable-bubble" data-r="10,60,300,40"><div class="hatch-agent-bubble-bg" data-r="10,60,300,40"><span class="sr-only">BOZ:</span>siap</div></div>
    <div class="hatch-chat-groupable-bubble" data-r="200,110,180,40"><p>Anda: gimana?</p></div>
    <div class="hatch-chat-groupable-bubble" data-r="200,160,180,40"><p>Anda:</p><p>lihat ini</p></div>
    <div class="hatch-chat-groupable-bubble" data-r="200,210,180,40"><p>kata Anda: benar</p></div>
    <div class="hatch-agent-bubble-bg" data-r="10,260,300,40"><span class="sr-only">Muse:</span><p>terakhir</p></div>`);
  assert.deepStrictEqual(w.probe().messages.map((m) => m.role[0] + '|' + m.text),
    ['u|hapus aja', 'a|siap', 'u|Anda: gimana?', 'u|Anda:lihat ini', 'u|kata Anda: benar', 'a|terakhir']);
  assert.strictEqual(w.run('extractLastReply', { maxLength: 500 }), 'terakhir');
  assert.strictEqual(JSON.parse(w.run('activityProbe')).lastReplyPreview, 'terakhir');
});
test('nama akun tidak pernah diambil dari label atau isi chat', () => {
  const AVATAR = '<img src="https://muse.ai/a.png" data-r="20,20,40,40">';
  const near = (html) => page(AVATAR + html);
  const name = (w) => {
    w.Range.prototype.getBoundingClientRect = function () { return this.startContainer.parentElement.getBoundingClientRect(); };
    w.HTMLCanvasElement.prototype.getContext = () => { throw new Error('x'); };
    return JSON.parse(w.run('profileProbe')).name;
  };
  const bubble = (t) => `<div class="hatch-chat-groupable-bubble"><span class="sr-only" data-r="20,62,1,1">Anda:</span><p data-r="20,64,60,20">${t}</p></div>`;
  assert.strictEqual(name(near(bubble('hapus aja'))), '');
  assert.strictEqual(name(near('<p data-r="20,62,60,20">Anda:</p>')), '');
  assert.strictEqual(name(near('<p data-r="20,62,60,20">You</p>')), '');
  assert.strictEqual(name(near(bubble('oke') + '<h2 data-r="20,66,60,20">BOZ</h2>')), 'BOZ');
  assert.strictEqual(name(page(`<button aria-label="Anda:" data-r="10,10,50,50">${AVATAR}</button>`)), '');
  assert.strictEqual(name(page(`<button aria-label="BOZ" data-r="10,10,50,50">${AVATAR}</button>`)), 'BOZ');
});
test('waktu dan status di dekat avatar bukan nama akun', () => {
  const AVATAR = '<img src="https://muse.ai/a.png" data-r="20,20,40,40">';
  const read = (html) => {
    const w = page(html);
    w.Range.prototype.getBoundingClientRect = function () { return this.startContainer.parentElement.getBoundingClientRect(); };
    w.HTMLCanvasElement.prototype.getContext = () => { throw new Error('x'); };
    const { name, trusted } = JSON.parse(w.run('profileProbe'));
    return [name, trusted];
  };
  for (const t of ['baru saja', 'Tidak ada aktivitas', '12 dtk lalu', '5 menit yang lalu', '2 jam lalu', 'kemarin', 'just now', '5m ago',
    'No activity', 'No recent activity', 'Aktif', 'Online', 'Sedang mengetik…', '10:32 PM', 'Baru saja · Tidak ada aktivitas', 'Obrolan']) {
    assert.deepStrictEqual(read(`${AVATAR}<p data-r="20,62,60,20">${t}</p>`), ['', false], t);
    assert.deepStrictEqual(read(`<button aria-label="${t}" data-r="10,10,50,50">${AVATAR}</button>`), ['', false], t);
  }
  // Nama yang benar tetap terbaca di sebelah teks statusnya.
  assert.deepStrictEqual(read(`${AVATAR}<p data-r="20,62,60,20">baru saja</p><p data-r="20,80,60,20">BOZ</p>`), ['BOZ', false]);
  assert.deepStrictEqual(read(`<button aria-label="Buka menu" data-r="10,10,50,50">${AVATAR}</button>`), ['', false]);
  const agent = (n) => `<div class="hatch-chat-groupable-bubble"><span class="sr-only">${n}:</span><div class="hatch-agent-bubble-bg" data-r="10,300,200,40">halo</div></div>`;
  assert.deepStrictEqual(read(`${AVATAR}<p data-r="20,62,60,20">Tugas baru</p>${agent('BOZ')}${agent('BOZ')}${agent('Muse')}`), ['BOZ', true]);
  assert.deepStrictEqual(read(`<title>Tidak ada aktivitas - Muse</title>${agent('Muse')}`), ['', false]);
});
test('cek sesi lewat halaman hanya di muse.ai', () => {
  const asked = [];
  const ask = (url) => { const w = page('', url); w.fetch = (path) => { asked.push(path); return new Promise(() => {}); };
    return [w.run('sessionProbe'), w.run('sessionProbeResult')]; };
  assert.deepStrictEqual(ask('https://muse.ai/'), [true, '']);
  assert.deepStrictEqual(ask('https://www.facebook.com/login'), [false, '']);
  assert.deepStrictEqual(ask('https://notmuse.ai/'), [false, '']);
  assert.deepStrictEqual(asked, ['/api/hatch/invite']);
});
test('tombol stop terlihat / tersembunyi', () => {
  assert.strictEqual(page(CHAT + '<button aria-label="Stop generating">x</button>').probe().stop, true);
  assert.strictEqual(page(CHAT + '<div hidden><button aria-label="Stop">x</button></div>').probe().stop, false);
});
test('ekstraksi handoff tetap teks saja', () => {
  const out = JSON.parse(page(CHAT).run('extractConversation', { maxMessages: 2 }));
  assert.deepStrictEqual(out, [{ role: 'assistant', text: 'hai juga' }, { role: 'user', text: 'gambar dong' }]);
});
test('buka obrolan lewat tautan tersembunyi, sekali klik', () => {
  const w = page(CHAT);
  assert.strictEqual(w.run('openThread', { path: '/c/abc' }), true);
  assert.deepStrictEqual(w.clicks, ['Resep   masak']);
  assert.strictEqual(w.run('openThread', { path: '/' }), true);
  assert.strictEqual(w.clicks.length, 1);
});
test('laci daftar tidak pernah menekan tombol obrolan baru', () => {
  const w = page('<button data-r="0,0,100,30">+ New side chat</button><button data-r="0,40,100,30">Side chats</button>');
  assert.strictEqual(w.run('openThreadList'), true);
  assert.deepStrictEqual(w.clicks, ['Side chats']);
  assert.strictEqual(page('<button data-r="0,0,100,30">Chat settings</button>').run('openThreadList'), false);
});
test('obrolan baru: sampingan didahulukan, tidak menebak', () => {
  const w = page('<button data-r="0,0,100,30">New chat</button><button data-r="0,40,100,30">+ New side chat</button>');
  assert.strictEqual(w.run('newThread'), true);
  assert.deepStrictEqual(w.clicks, ['+ New side chat']);
  const none = page('<button data-r="0,0,100,30">Delete chat</button><button hidden>New chat</button>');
  assert.strictEqual(none.run('newThread'), false);
  assert.deepStrictEqual(none.clicks, []);
});
test('monitor balasan masih jalan', () => {
  const p = JSON.parse(page(CHAT).run('activityProbe'));
  assert.strictEqual(p.hasStopButton, false); assert.strictEqual(p.lastReplyPreview, 'hai juga');
});
console.log(count + ' lulus');
