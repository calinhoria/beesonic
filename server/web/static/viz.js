// The visualizer in the full player: buttons, presets and settings, and the player's sound for the engine that draws.
// In a browser that is BelViz on WebGPU (its files are the server's visualizer folder, see docs/visualizer.md); in the
// desktop app it is the app itself, which draws on top of the page (window.BeeSonicNative, see desktop/).
(() => {
  'use strict';
  const native = window.BeeSonicNative, B = document.documentElement.dataset.base || '';
  if (window.BeeSonicViz && !native) return; // desktop app 0.1.0 brings buttons of its own
  const $ = (s, el = document) => el.querySelector(s), $$ = (s, el = document) => [...el.querySelectorAll(s)];
  const ios = /iPhone|iPad/.test(navigator.userAgent) || (/Mac/.test(navigator.userAgent) && navigator.maxTouchPoints > 1);
  const FRAMES = 8192; // what an analyser keeps: a page that is held up for 0.17 s loses nothing
  const HEIGHTS = { low: 360, normal: 540, high: 720, full: 1080 };
  const PACKS = { themes: 'BelViz themes', milkdrop: 'MilkDrop classic', 'milkdrop-full': 'MilkDrop full' };

  // ---------- what is kept in this browser ----------
  const kept = { on: false, pack: 'themes', name: 'boombox-neon', change: 'never', quality: 'high', limit: false, fps: false };
  try { Object.assign(kept, JSON.parse(localStorage.viz || '{}')); } catch { /* none, or off */ }
  if (!HEIGHTS[kept.quality]) kept.quality = 'high';
  const keep = (x) => { Object.assign(kept, x); try { localStorage.viz = JSON.stringify(kept); } catch { /* full or off */ } drawSettings(); };

  // ---------- the engines ----------
  const lists = new Map();
  async function files(path, type = 'arrayBuffer') {
    const r = await fetch(`${B}/visualizer/${path}`); if (!r.ok) throw new Error(`${path}: ${r.status}`); return r[type]();
  }
  /** BelViz in this page, on a canvas in the cover's place. */
  const web = {
    packs: ['themes'],
    async list() { return files('list', 'json'); },
    async start() {
      const { BelViz } = await import(`${B}/visualizer/belviz.js`);
      const c = document.createElement('canvas'); c.id = 'viz-canvas'; c.setAttribute('aria-hidden', 'true'); c.width = 1280; c.height = 720;
      $('#fp-art').append(c); this.canvas = c; this.engine = await BelViz.create(c);
      if (this.about) this.engine.track(this.about);
    },
    async show(pack, id) {
      const preset = (await list(pack)).find((p) => p.id === id); if (!preset) throw new Error('no such preset');
      const all = await Promise.all([`${id}.belviz`, ...preset.files].map(async (f) => [f, new Uint8Array(await files('themes/' + f.split('/').map(encodeURIComponent).join('/')))]));
      await this.engine.show(`${id}.belviz`, all);
    },
    sound(pcm, rate) { const f = new Float32Array(pcm.length); for (let i = 0; i < f.length; i++) f[i] = pcm[i] / 32768; this.engine?.push(f, rate); },
    song(song, cover) { this.about = { ...song, cover }; this.engine?.track(this.about); },
    position(s) { this.engine?.position(s); },
    options() { },
    draw(box, seen) {
      if (!this.engine || !seen) return false;
      const dense = window.devicePixelRatio || 1, scale = Math.min(1, HEIGHTS[kept.quality] / (box.height * dense));
      const [w, h] = [box.width, box.height].map((v) => Math.max(1, Math.round(v * dense * scale)));
      if (this.canvas.width !== w || this.canvas.height !== h) { this.canvas.width = w; this.canvas.height = h; }
      this.engine.draw((performance.now() - began) / 1000); return true;
    },
  };
  /** The desktop app: it is told where the picture goes, and draws by itself. */
  const app = native && {
    packs: ['themes', 'milkdrop', 'milkdrop-full'],
    list: (pack) => native.list(pack), start: async () => { app.options(); },
    show: (pack, id) => native.show(pack, id), sound: (pcm, rate) => native.sound(pcm, rate),
    song: (song, cover) => native.song(song, cover), position: (s) => native.position(s),
    options: () => native.options({ height: HEIGHTS[kept.quality], limit: kept.limit, fps: kept.fps }),
    draw(box, seen) { native.place(seen ? { x: box.left, y: box.top, width: box.width, height: box.height, page: innerHeight } : null); return seen; },
  };
  const engine = app || web, began = performance.now();
  const list = (pack) => { if (!lists.has(pack)) { const l = engine.list(pack); lists.set(pack, l); l.catch(() => lists.delete(pack)); } return lists.get(pack); };
  /** Why there is no visualizer here; empty when there is. */
  async function missing() {
    if (native) return '';
    if (ios) return 'Not on iPhone or iPad: they would stop the music when the screen turns off.';
    if (!isSecureContext) return 'Browsers only allow it over https. Open BeeSonic by its https address, or use the desktop app.';
    if (!navigator.gpu) return 'This browser has no WebGPU. A recent Chrome, Edge or Safari has it.';
    try { if ((await list('themes')).length) return ''; } catch { /* below */ }
    return 'This server does not have the visualizer files yet.';
  }

  // ---------- sound ----------
  let ctx = null, taps = [], last = 0, woken = 0;
  /** One audio element, split into left and right. What it plays still goes to the speakers. */
  function tap(el) {
    const source = ctx.createMediaElementSource(el), split = ctx.createChannelSplitter(2);
    source.connect(ctx.destination); source.connect(split);
    const sides = [0, 1].map((side) => { const a = ctx.createAnalyser(); a.fftSize = FRAMES; split.connect(a, side); return a; });
    return { el, sides, data: [new Float32Array(FRAMES), new Float32Array(FRAMES)] };
  }
  /** Once the sound goes through here it cannot be taken back, so not before somebody turns the visualizer on. */
  function listen() {
    if (ctx) return;
    ctx = new AudioContext(); ctx.resume();
    taps = window.BeeSonic.audio.map(tap); last = ctx.currentTime;
  }
  /** The samples played since the last time, at full volume whatever the player's is. */
  function sound() {
    const now = ctx.currentTime, count = Math.min(FRAMES, Math.round((now - last) * ctx.sampleRate));
    if (count <= 0) return;
    last = now;
    const out = new Int16Array(count * 2), loudest = Math.max(...taps.map((t) => (t.el.paused ? 0 : t.el.volume)), 0.01);
    for (const { el, sides, data } of taps) {
      if (el.paused) continue;
      sides.forEach((a, side) => {
        a.getFloatTimeDomainData(data[side]);
        for (let i = 0, from = FRAMES - count; i < count; i++) out[i * 2 + side] = Math.max(-32767, Math.min(32767, out[i * 2 + side] + data[side][from + i] / loudest * 32767));
      });
    }
    engine.sound(out, ctx.sampleRate);
  }

  // ---------- drawing ----------
  let on = false, ready = null, fill = false, song = 0, changed = 0, second = -1, drawnAt = 0, seenNow = false, failure = '';
  const player = () => $('#fullplayer');
  /** The cover's place, or nothing while it cannot be seen or, for the app, something of the page lies over it. */
  function place(box) {
    if (!on || !window.BeeSonic.here || document.hidden) return null;
    const r = box.getBoundingClientRect(); if (!(r.width > 0)) return null;
    if (!native) return r;
    const steps = [0.02, 0.25, 0.5, 0.75, 0.98];
    const clear = steps.every((x) => steps.every((y) => { const el = document.elementFromPoint(r.left + r.width * x, r.top + r.height * y); return el && box.contains(el); }));
    return clear ? r : null;
  }
  const counter = { frames: 0, work: 0, since: 0 };
  function frame() {
    if (on || seenNow) requestAnimationFrame(frame); else running = false;
    const now = performance.now(), p = player(), box = $('#fp-art');
    if (!on || !window.BeeSonic.here || p.classList.contains('hidden')) fill = false;
    p.classList.toggle('viz', on && !failure && window.BeeSonic.here); p.classList.toggle('vizfill', fill);
    // Half a refresh early is on time: a limit of 30 on a 60 Hz screen is every second picture.
    if (!native && kept.limit && now - drawnAt < 1000 / 30 - 6) return;
    const r = place(box), t = window.BeeSonic.song;
    if (t && t.id !== song) { newSong(t); }
    else if (on && kept.change > 0 && r && now - changed > kept.change * 1000) { changed = now; step(0).catch(report); }
    const at = Math.floor(window.BeeSonic.position / 1000); if (at !== second) { second = at; engine.position(at); }
    if (ctx) {
      // The players' sound goes through here: it must not stay stopped after a call or another sound device.
      if (ctx.state !== 'running' && now - woken > 1000) { woken = now; ctx.resume().catch(() => {}); }
      if (r && ctx.state === 'running') sound(); else last = ctx.currentTime;
    }
    try {
      seenNow = !!engine.draw(r, !!r);
      if (seenNow && !native) { counter.frames++; counter.work += performance.now() - now; }
    } catch (e) { report(e); }
    drawnAt = now;
    if (now - counter.since > 500) {
      const label = $('#viz-fps'); if (label) { label.hidden = native || !kept.fps || !seenNow; label.textContent = `${Math.round(counter.frames * 1000 / (now - counter.since))} fps · ${(counter.work / Math.max(1, counter.frames)).toFixed(1)} ms`; }
      counter.frames = counter.work = 0; counter.since = now;
    }
  }
  let running = false;
  function run() { if (!running) { running = true; requestAnimationFrame(frame); } }
  async function newSong(t) {
    const first = !song; song = t.id;
    const about = { title: t.title, artist: t.artist, album: t.album, seconds: Math.round(t.seconds) };
    engine.song(about);
    if (!first && on && kept.change === 'song') { changed = performance.now(); step(0).catch(report); }
    const r = await fetch(`${B}/rest/getCoverArt?id=tr_${t.id}&size=512`).catch(() => null);
    if (r && r.ok && /^image/.test(r.headers.get('content-type') || '')) { const cover = new Uint8Array(await r.arrayBuffer()); if (song === t.id) engine.song(about, cover); }
  }
  function report(e) { failure = String((e && e.message) || e); console.error('visualizer:', failure); drawSettings(); }

  // ---------- choosing ----------
  function turn(want) {
    if (want === on || !window.BeeSonic) return;
    on = want; keep({ on });
    if (on) {
      failure = ''; listen(); changed = performance.now(); run();
      ready ??= (async () => { await engine.start(); await engine.show(kept.pack, kept.name).catch(() => engine.show('themes', 'boombox-neon')); })();
      ready.then(drawButtons, (e) => { ready = null; $('#viz-canvas')?.remove(); report(e); });
    }
    drawButtons();
  }
  async function show(pack, name) {
    changed = performance.now(); keep({ pack, name });
    if (ready) { await ready; await engine.show(pack, name); failure = ''; }
  }
  async function step(by) {
    const all = await list(kept.pack); if (!all.length) return;
    const at = all.findIndex((p) => p.id === kept.name);
    await show(kept.pack, all[by ? (at + by + all.length) % all.length : (at + 1 + Math.floor(Math.random() * (all.length - 1))) % all.length].id);
  }
  function openPlayer() { if (player()?.classList.contains('hidden')) $('#player')?.click(); }
  async function menu(id) {
    if (id === 'viz:toggle') { turn(!on); if (on) openPlayer(); return; }
    if (id !== 'viz:random' || !on) { openPlayer(); turn(true); }
    if (id === 'viz:fill') { fill = !fill; return; }
    try {
      if (id.startsWith('preset:')) { const cut = id.indexOf('/'); await show(id.slice(7, cut), id.slice(cut + 1)); } else await step({ 'viz:next': 1, 'viz:back': -1 }[id] || 0);
    } catch (e) { report(e); }
  }
  addEventListener('keydown', (e) => { if (e.key === 'Escape' && fill) { fill = false; e.preventDefault(); e.stopImmediatePropagation(); } }, true);

  const ICONS = {
    toggle: ['Visualizer', '<path d="M4 10v4M8 6v12M12 3v18M16 7v10M20 10v4"/>'],
    random: ['Another preset', '<path d="M12 3l1.8 5.2L19 10l-5.2 1.8L12 17l-1.8-5.2L5 10l5.2-1.8zM19 16v5M16.5 18.5h5"/>'],
    fill: ['Fill the window (Esc to leave)', '<path d="M8 3H3v5M16 3h5v5M8 21H3v-5M16 21h5v-5"/>'],
  };
  /** Next to the device picker, below the picture. */
  function buttons() {
    const beside = $('#fp-devices-btn')?.parentElement; if (!beside) return;
    const row = document.createElement('div'); row.id = 'viz-buttons'; row.className = 'flex shrink-0';
    for (const [id, [label, path]] of Object.entries(ICONS)) {
      const b = document.createElement('button'); b.type = 'button'; b.className = 'ctl'; b.dataset.viz = id; b.title = label; b.setAttribute('aria-label', label);
      b.innerHTML = `<svg class="i size-5" viewBox="0 0 24 24" aria-hidden="true">${path}</svg>`;
      b.onclick = () => menu('viz:' + id); row.append(b);
    }
    beside.after(row); drawButtons();
    const label = document.createElement('div'); label.id = 'viz-fps'; label.hidden = true; $('#fp-art').append(label);
    $('#fp-art').addEventListener('dblclick', () => { if (on) fill = !fill; });
    // A page may only start sound after a click or a key, so a visualizer that was on comes back with the first one.
    if (kept.on) for (const e of ['click', 'keydown']) addEventListener(e, () => { if (kept.on) turn(true); }, { once: true });
  }
  function drawButtons() {
    for (const b of $$('[data-viz]')) {
      const main = b.dataset.viz === 'toggle'; b.hidden = !main && !on; b.classList.toggle('!hidden', !main && !on);
      if (main) { b.classList.toggle('on', on); b.setAttribute('aria-pressed', on); }
    }
  }

  // ---------- Settings → Visualizer ----------
  async function drawSettings() {
    const card = $('#set-viz'); if (!card) return;
    const why = await why0; $('[data-vz=why]', card).textContent = why || (failure && `It stopped: ${failure}`); $('[data-vz=why]', card).hidden = !why && !failure;
    $('[data-vz=form]', card).hidden = !!why; if (why) return;
    const pack = $('[data-vz=pack]', card), preset = $('[data-vz=name]', card);
    if (!pack.options.length) for (const p of engine.packs) pack.add(new Option(PACKS[p], p));
    if (!engine.packs.includes(kept.pack)) Object.assign(kept, { pack: 'themes', name: 'boombox-neon' });
    pack.value = kept.pack; pack.closest('label').hidden = engine.packs.length < 2;
    const all = await list(kept.pack).catch(() => []);
    if (preset.dataset.pack !== kept.pack) { preset.replaceChildren(...all.map((p) => new Option(p.title, p.id))); preset.dataset.pack = kept.pack; }
    preset.value = kept.name;
    for (const k of ['quality', 'change']) $(`[data-vz=${k}]`, card).value = kept[k];
    for (const k of ['on', 'limit', 'fps']) $(`[data-vz=${k}]`, card).checked = kept[k];
  }
  document.addEventListener('change', async (e) => {
    const k = e.target.dataset?.vz, v = e.target.type === 'checkbox' ? e.target.checked : e.target.value; if (!k) return;
    if (k === 'on') turn(v);
    else if (k === 'pack') { const all = await list(v).catch(() => []); if (all.length) show(v, all[0].id).catch(report); }
    else if (k === 'name') show(kept.pack, v).catch(report);
    else { keep({ [k]: k === 'change' && +v ? +v : v }); if (ready) engine.options(); }
  });

  let why0 = Promise.resolve('');
  window.BeeSonicViz = { menu, turn, show, get state() { return { on, fill, ready: !!ready, seen: seenNow, failure, context: ctx && ctx.state, ...kept, on }; } };
  (async () => {
    if (!window.BeeSonic || !$('#fp-art')) return;
    why0 = missing(); document.body.addEventListener('htmx:afterSettle', drawSettings); drawSettings();
    if (!await why0) buttons();
  })();
})();
