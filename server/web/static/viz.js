// The visualizer in the full player: buttons, presets and settings, and the player's sound for the engine that draws.
// In a browser that is BelViz on WebGPU and projectM on WebGL (their files are the server's visualizer folder, see
// docs/visualizer.md); in the desktop app it is the app itself, which draws on top of the page (window.BeeSonicNative,
// see desktop/).
(() => {
  'use strict';
  const native = window.BeeSonicNative, B = document.documentElement.dataset.base || '';
  if (window.BeeSonicViz && !native) return; // desktop app 0.1.0 brings buttons of its own
  const $ = (s, el = document) => el.querySelector(s), $$ = (s, el = document) => [...el.querySelectorAll(s)];
  const ios = /iPhone|iPad/.test(navigator.userAgent) || (/Mac/.test(navigator.userAgent) && navigator.maxTouchPoints > 1);
  const FRAMES = 8192; // what an analyser keeps: a page that is held up for 0.17 s loses nothing
  const HEIGHTS = { low: 360, normal: 540, high: 720, full: 1080 };
  const PACKS = { themes: 'BelViz themes', panels: 'Front panels', scenes: 'High-end scenes', party: 'Party', milkdrop: 'MilkDrop classic', 'milkdrop-full': 'MilkDrop full' };
  const belviz = (pack) => ['themes', 'panels', 'scenes', 'party'].includes(pack); // the others are projectM's
  const named = (pack) => pack === 'themes' || pack === 'panels'; // these show the song themselves

  // ---------- what is kept in this browser ----------
  const kept = { on: false, pack: 'themes', name: 'boombox-neon', change: 'never', quality: 'high', limit: false, fps: false, text: false, city: '', last: {} };
  try { Object.assign(kept, JSON.parse(localStorage.viz || '{}')); } catch { /* none, or off */ }
  if (!HEIGHTS[kept.quality]) kept.quality = 'high';
  const keep = (x) => { Object.assign(kept, x); try { localStorage.viz = JSON.stringify(kept); } catch { /* full or off */ } drawSettings(); };

  // ---------- the engines ----------
  const lists = new Map();
  async function files(path, type = 'arrayBuffer') {
    const r = await fetch(`${B}/visualizer/${path}`); if (!r.ok) throw new Error(`${path}: ${r.status}`); return r[type]();
  }
  /** One engine of this page: its canvas in the cover's place, made with it when its first preset is shown. */
  const part = (id, make, load) => ({
    async start() {
      const c = this.canvas = document.createElement('canvas'); c.id = id; c.className = 'viz-canvas'; c.hidden = true; c.setAttribute('aria-hidden', 'true'); c.width = 1280; c.height = 720;
      $('#fp-art').append(c);
      c.addEventListener('webglcontextlost', () => { this.stop(); if (web.part === this) { web.part = null; report('the browser took the graphics back'); } });
      try { this.engine = await make(c); } catch (e) { this.stop(); throw e; }
    },
    stop() { this.canvas.remove(); this.engine = this.ready = null; },
    load,
  });
  const web = {
    packs: [], part: null, asked: 0, plays: true,
    // BelViz, on WebGPU.
    themes: part('viz-canvas', async (c) => {
      const { BelViz } = await import(`${B}/visualizer/belviz.js`), e = await BelViz.create(c); if (web.about) e.track(web.about); e.playing?.(web.plays); return e;
    }, async function (preset, pack) {
      const all = await Promise.all([`${preset.id}.belviz`, ...preset.files].map(async (f) => [f, new Uint8Array(await files(pack + '/' + f.split('/').map(encodeURIComponent).join('/')))]));
      return () => this.engine.show(`${preset.id}.belviz`, all);
    }),
    // projectM, on WebGL.
    milk: part('viz-milk', async (c) => (await import(`${B}/visualizer/projectm.js`)).ProjectM.create(c), async function (preset, pack) {
      const text = await files(`${pack}/${encodeURIComponent(preset.id)}.milk`, 'text'); return () => this.engine.show(text);
    }),
    list: (pack) => files('list?pack=' + pack, 'json'),
    async start() { },
    /** False when another preset was asked for meanwhile. */
    async show(pack, id) {
      const mine = ++this.asked, p = belviz(pack) ? this.themes : this.milk;
      const preset = (await list(pack)).find((x) => x.id === id); if (!preset) throw new Error('no such preset');
      const [go] = await Promise.all([p.load(preset, pack), p.ready ??= p.start()]);
      if (mine !== this.asked) return false;
      await go(); if (mine !== this.asked) return false;
      this.part = p; for (const x of [this.themes, this.milk]) if (x.canvas) x.canvas.hidden = x !== p;
      return true;
    },
    sound(pcm, rate) { const f = new Float32Array(pcm.length); for (let i = 0; i < f.length; i++) f[i] = pcm[i] / 32768; this.part?.engine.push(f, rate); },
    song(song, cover) { this.about = { ...song, cover }; this.themes.engine?.track(this.about); },
    position(s) { this.themes.engine?.position(s); },
    playing(yes) { this.plays = yes; this.themes.engine?.playing?.(yes); },
    options() { },
    draw(box, seen) {
      if (!this.part || !seen) return false;
      const c = this.part.canvas, dense = window.devicePixelRatio || 1, scale = Math.min(1, HEIGHTS[kept.quality] / (box.height * dense));
      const [w, h] = [box.width, box.height].map((v) => Math.max(1, Math.round(v * dense * scale)));
      if (c.width !== w || c.height !== h) { c.width = w; c.height = h; }
      this.part.engine.draw((performance.now() - began) / 1000); return true;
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
  let note = ''; // what this page cannot show, though it has a visualizer
  /** Finds the packs this page can show. Returns why there are none; empty when there are. */
  async function missing() {
    if (native) return '';
    if (ios) return 'Not on iPhone or iPad: they would stop the music when the screen turns off.';
    const themes = !isSecureContext ? 'Browsers only allow the BelViz themes, panels and scenes over https: open BeeSonic by its https address, or use the desktop app.'
      : !navigator.gpu ? 'The BelViz themes, panels and scenes need WebGPU, which this browser does not have. A recent Chrome, Edge or Safari has it.' : '';
    let gl = false; try { const g = document.createElement('canvas').getContext('webgl2'); gl = !!g; g?.getExtension('WEBGL_lose_context')?.loseContext(); } catch { /* none */ }
    const there = await Promise.all(Object.keys(PACKS).map(async (p) => ((belviz(p) ? !themes : gl) && (await list(p).catch(() => [])).length ? p : '')));
    web.packs = there.filter(Boolean); if (web.packs.length) { note = themes; return ''; }
    return !gl && themes ? themes : 'This server does not have the visualizer files yet.';
  }
  /** A choice this page cannot show gives way to one that it can. */
  async function settle() {
    if (engine.packs.includes(kept.pack)) return;
    const pack = engine.packs[0]; Object.assign(kept, { pack, name: pack === 'themes' ? 'boombox-neon' : (await list(pack))[0].id });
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
  let on = false, ready = null, fill = false, song = 0, changed = 0, second = -1, plays = null, drawnAt = 0, seenNow = false, failure = '';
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
  /** The temperature outside, asked by the server; again every half hour, sooner while it cannot be had. */
  const outside = { city: null, celsius: null, next: 0 };
  function temperature() {
    if (outside.city !== kept.city) Object.assign(outside, { city: kept.city, celsius: null, next: 0 });
    if (performance.now() >= outside.next) {
      const { city } = outside; outside.next = performance.now() + 60000;
      files('weather?city=' + encodeURIComponent(city), 'json').then(({ celsius }) => { if (city === outside.city) Object.assign(outside, { celsius, next: performance.now() + 1800000 }); }, () => {});
    }
    return outside.celsius === null ? '' : `${outside.celsius}°C  ·  `;
  }
  const clock = () => { const d = new Date(); return temperature() + [d.getHours(), d.getMinutes()].map((n) => String(n).padStart(2, '0')).join(':'); };
  /** The song, the time and the temperature over a MilkDrop preset or a scene; the themes and panels have places of their own for the song. */
  let captioned = '';
  function caption(t) {
    const lines = t && on && !failure && kept.text && !named(kept.pack) ? [t.title || '', t.artist || '', clock()] : ['', '', ''], key = lines.join('\n'); if (key === captioned) return;
    captioned = key; native?.caption?.(...lines);
    ['title', 'artist', 'clock'].forEach((k, i) => { const el = $('#viz-' + k); if (el) { el.textContent = lines[i]; el.hidden = !lines[i]; } });
  }
  const counter = { frames: 0, work: 0, since: 0 };
  function frame() {
    if (on || seenNow) requestAnimationFrame(frame); else running = false;
    const now = performance.now(), p = player(), box = $('#fp-art');
    if (!on || !window.BeeSonic.here || p.classList.contains('hidden')) fill = false;
    p.classList.toggle('viz', on && !failure && window.BeeSonic.here); p.classList.toggle('vizfill', fill);
    // Half a refresh early is on time: a limit of 30 on a 60 Hz screen is every second picture.
    if (!native && kept.limit && now - drawnAt < 1000 / 30 - 6) return;
    const r = place(box), t = window.BeeSonic.song; caption(t);
    if (t && t.id !== song) { newSong(t); }
    else if (on && kept.change > 0 && r && now - changed > kept.change * 1000) { changed = now; step(0).catch(report); }
    const at = Math.floor(window.BeeSonic.position / 1000); if (at !== second) { second = at; engine.position(at); }
    if (window.BeeSonic.playing !== plays) { plays = window.BeeSonic.playing; engine.playing?.(!!plays); }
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
  function report(e) {
    if (refused(e)) { say('This preset has a mistake in it'); return; } // the one before goes on
    failure = String((e && e.message) || e); console.error('visualizer:', failure); drawSettings();
  }

  // ---------- choosing ----------
  function turn(want) {
    if (want === on || !window.BeeSonic) return;
    on = want; keep({ on });
    if (on) {
      failure = ''; listen(); changed = performance.now(); run();
      if (!ready) { ready = engine.start(); show(kept.pack, kept.name).catch(() => step(1)).catch(report); }
    }
    drawButtons();
  }
  async function show(pack, name, before = '') {
    changed = performance.now(); keep({ pack, name, last: { ...kept.last, [pack]: name } }); if (!ready) return;
    await ready; if (await engine.show(pack, name) === false) return;
    if (failure) { failure = ''; drawSettings(); }
    if (on) say(before + ((await list(pack)).find((p) => p.id === name)?.title || name));
  }
  /** A pack, at the preset it was left at. */
  async function showPack(pack) {
    const all = await list(pack), name = (all.find((p) => p.id === kept.last[pack]) || all[0])?.id;
    if (name) await show(pack, name, PACKS[pack] + '  ·  ');
  }
  let saying = 0;
  /** A few words on the picture, or on the cover when there is none, for a moment. */
  function say(text) {
    const label = $('#viz-name'); clearTimeout(saying);
    native?.name?.(text); if (label) { label.textContent = text; label.classList.add('on'); } // the app's picture lies over the page
    saying = setTimeout(() => { native?.name?.(''); label?.classList.remove('on'); }, 2500);
  }
  const refused = (e) => /^preset refused/.test(e?.message);
  async function step(by) {
    const all = await list(kept.pack); if (!all.length) return;
    if (all.length === 1 && seenNow && all[0].id === kept.name) { say(all[0].title); return; } // the only one goes on
    // Some MilkDrop files have mistakes that projectM does not take: on to the one after.
    for (let tries = 5; ; tries--) {
      const at = all.findIndex((p) => p.id === kept.name), { id } = all[by ? (at + by + all.length) % all.length : (at + 1 + Math.floor(Math.random() * (all.length - 1))) % all.length];
      try { return await show(kept.pack, id); } catch (e) { if (!refused(e) || !tries) throw e; if (kept.name !== id) return; }
    }
  }
  function openPlayer() { if (player()?.classList.contains('hidden')) $('#player')?.click(); }
  function setFill(want) { fill = want; say(fill ? 'Fills the window' : 'Back in the player'); }
  async function menu(id) {
    if (id === 'viz:fps') { keep({ fps: !kept.fps }); if (ready) engine.options(); say(kept.fps ? 'Frame rate shown' : 'Frame rate hidden'); return; }
    if (id === 'viz:text') { keep({ text: !kept.text }); say(`Song, time and temperature${named(kept.pack) ? ' (not over themes and panels)' : ''}: ${kept.text ? 'on' : 'off'}`); return; }
    if (id === 'viz:toggle') { turn(!on); if (on) openPlayer(); say(on ? 'Visualizer on' : 'Visualizer off'); return; }
    if (id !== 'viz:random' || !on) { openPlayer(); turn(true); }
    if (id === 'viz:fill') { setFill(!fill); return; }
    try {
      if (id.startsWith('preset:')) { const cut = id.indexOf('/'); await show(id.slice(7, cut), id.slice(cut + 1)); } else if (id === 'viz:pack') await showPack(engine.packs[(engine.packs.indexOf(kept.pack) + 1) % engine.packs.length]);
      else await step({ 'viz:next': 1, 'viz:back': -1 }[id] || 0);
    } catch (e) { report(e); }
  }
  addEventListener('keydown', (e) => { if (e.key === 'Escape' && fill && !document.querySelector('dialog[open]')) { setFill(false); e.preventDefault(); e.stopImmediatePropagation(); } }, true);

  // Only in the full player, and not while somebody types or a menu is open.
  const KEYS = { ArrowDown: 'next', ArrowUp: 'back', p: 'pack', r: 'random', f: 'fill', v: 'toggle', s: 'search', i: 'fps', t: 'text', '?': 'help' };
  const HELP = [['V', 'Show or hide the visualizer'], ['P', 'Next pack of presets'], ['↑  ↓', 'Previous or next preset'], ['R', 'Random preset'], ['S', 'Search presets'], ['F', 'Fill the window, Esc to leave'], ['T', 'Song, time and temperature, not over themes and panels'], ['I', 'Show or hide the frame rate'],
    ['←  →', 'Previous or next song'], ['Space', 'Play or pause'], ['?', 'These shortcuts']];
  addEventListener('keydown', (e) => {
    const what = KEYS[e.key.length === 1 ? (e.shiftKey ? e.key.toUpperCase() : e.key.toLowerCase()) : e.key]; if (!what || !$('#viz-buttons') || !player() || player().classList.contains('hidden')) return;
    if (e.defaultPrevented || e.metaKey || e.ctrlKey || e.altKey || (e.shiftKey && e.key.length > 1) || document.querySelector('dialog[open]')) return;
    const field = e.target.closest?.('input, textarea, select, [contenteditable]'); if (field && (field.type !== 'range' || e.key.startsWith('Arrow'))) return;
    if (!on && !['toggle', 'search', 'help'].includes(what)) return;
    e.preventDefault(); if (e.repeat) return;
    if (what === 'search') search(); else if (what === 'help') help(); else menu('viz:' + what);
  });

  // The song and play keys are the player's own (app.js): here is only said what came of them.
  addEventListener('keydown', (e) => {
    const song = /^Arrow(Left|Right)$/.test(e.key); if ((!song && e.code !== 'Space') || e.repeat || e.metaKey || e.ctrlKey || e.altKey) return;
    if (!$('#viz-name') || !player() || player().classList.contains('hidden') || document.querySelector('dialog[open]') || e.target.closest?.('input, textarea, select, [contenteditable]')) return;
    const S = window.BeeSonic, was = song ? S.song?.id : S.playing, until = performance.now() + 3000;
    const look = () => {
      if ((song ? S.song?.id : S.playing) !== was) { const t = S.song; if (!song) say(S.playing ? 'Playing' : 'Paused'); else if (t) say([t.title, t.artist].filter(Boolean).join(' · ')); } else if (performance.now() < until) setTimeout(look, 50);
    };
    look();
  }, true);

  // ---------- the shortcuts, on ? ----------
  let sheet = null;
  function help() {
    if (!sheet) {
      sheet = document.createElement('dialog'); sheet.id = 'viz-help'; sheet.setAttribute('aria-labelledby', 'viz-help-h');
      sheet.className = 'm-auto w-[min(92vw,26rem)] rounded-2xl border border-white/10 bg-zinc-900 p-5 text-zinc-100 shadow-2xl backdrop:bg-black/40';
      const h = document.createElement('h2'), list = document.createElement('dl'); h.id = 'viz-help-h'; h.className = 'text-base font-semibold'; h.textContent = 'Shortcuts'; h.tabIndex = -1; h.autofocus = true; h.style.outline = 'none';
      list.className = 'mt-4 grid grid-cols-[auto_1fr] items-center gap-x-4 gap-y-2 text-sm';
      for (const [keys, what] of HELP) {
        const dt = document.createElement('dt'), dd = document.createElement('dd'); dt.className = 'flex gap-1'; dd.className = 'text-zinc-300'; dd.textContent = what;
        for (const k of keys.split('  ')) { const b = document.createElement('kbd'); b.className = 'min-w-7 rounded border border-white/10 bg-zinc-950 px-1.5 py-0.5 text-center text-xs text-zinc-300'; b.textContent = k; dt.append(b); }
        list.append(dt, dd);
      }
      sheet.append(h, list); document.body.append(sheet);
      sheet.addEventListener('click', (e) => { if (e.target === sheet) sheet.close(); });
      sheet.addEventListener('keydown', (e) => { e.stopPropagation(); if (e.key === '?') { e.preventDefault(); sheet.close(); } });
    }
    sheet.showModal();
  }

  // ---------- searching the presets of all packs ----------
  const plain = (s) => s.normalize('NFD').replace(/[\u0300-\u036f]/g, '').toLowerCase();
  let finder = null;
  function makeFinder() {
    const d = document.createElement('dialog'); d.id = 'viz-search'; d.setAttribute('aria-label', 'Search presets');
    d.className = 'm-auto mt-[12vh] w-[min(92vw,36rem)] overflow-hidden rounded-2xl border border-white/10 bg-zinc-900 p-0 text-zinc-100 shadow-2xl backdrop:bg-black/40';
    d.innerHTML = `<div class="flex items-center gap-3 border-b border-white/5 px-4">
      <input type="text" role="combobox" aria-expanded="true" aria-controls="viz-found" aria-label="Search presets" autocomplete="off" spellcheck="false" placeholder="Search presets in all packs…" class="min-w-0 flex-1 bg-transparent py-4 text-base outline-none placeholder:text-zinc-500">
      <kbd class="hidden rounded border border-white/10 px-1.5 py-0.5 text-[10px] text-zinc-500 sm:block">Esc</kbd></div>
      <div id="viz-found" role="listbox" aria-label="Presets" class="max-h-[60vh] overflow-y-auto overscroll-contain p-2"></div>`;
    const input = $('input', d), found = $('#viz-found', d); let all = [], at = 0;
    const mark = (n) => {
      const rows = found.children; rows[at]?.setAttribute('aria-selected', 'false'); at = Math.max(0, Math.min(n, rows.length - 1));
      const row = rows[at]; if (row?.id) { row.setAttribute('aria-selected', 'true'); row.scrollIntoView({ block: 'nearest' }); input.setAttribute('aria-activedescendant', row.id); } else input.removeAttribute('aria-activedescendant');
    };
    const draw = () => {
      const words = plain(input.value).split(/\s+/).filter(Boolean), hits = all.filter((p) => words.every((w) => p.text.includes(w)));
      found.replaceChildren(...hits.map((p, i) => {
        const b = document.createElement('button'), name = document.createElement('span'), pack = document.createElement('span');
        b.type = 'button'; b.id = 'viz-hit-' + i; b.tabIndex = -1; b.setAttribute('role', 'option'); b.setAttribute('aria-selected', 'false'); b.dataset.pack = p.pack; b.dataset.id = p.id;
        b.className = 'flex w-full items-center gap-3 rounded-lg px-3 py-2 text-left text-sm hover:bg-white/5 aria-selected:bg-white/10';
        name.className = 'min-w-0 flex-1 truncate'; name.textContent = p.title; pack.className = 'shrink-0 text-xs text-zinc-500'; pack.textContent = PACKS[p.pack]; b.append(name, pack); return b;
      }));
      if (!hits.length) { const p = document.createElement('p'); p.className = 'px-4 py-8 text-center text-sm text-zinc-500'; p.textContent = 'No preset has that name.'; found.append(p); }
      at = 0; mark(words.length ? 0 : hits.findIndex((p) => p.pack === kept.pack && p.id === kept.name));
    };
    const pick = (b) => { if (!b?.dataset.id) return; d.close(); menu(`preset:${b.dataset.pack}/${b.dataset.id}`); };
    input.addEventListener('input', draw);
    found.addEventListener('click', (e) => pick(e.target.closest('button')));
    d.addEventListener('click', (e) => { if (e.target === d) d.close(); });
    d.addEventListener('keydown', (e) => {
      e.stopPropagation(); // the player's keys rest meanwhile
      if (e.isComposing) return;
      const by = { ArrowDown: 1, ArrowUp: -1, PageDown: 10, PageUp: -10 }[e.key];
      if (by) { e.preventDefault(); mark(at + by); } else if (e.key === 'Enter') { e.preventDefault(); pick(found.children[at]); }
    });
    document.body.append(d);
    return async () => {
      if (d.open) return; input.value = ''; all = []; d.showModal(); input.focus();
      // The full MilkDrop pack repeats some of the classic one: such a preset is listed once, in the pack in use if it is there.
      const packs = await Promise.all(engine.packs.map(async (pack) => (await list(pack).catch(() => [])).map((p) => ({ ...p, pack, text: plain(p.title + ' ' + PACKS[pack]) }))));
      const seen = new Map(); for (const p of packs.flat()) { const k = (belviz(p.pack) ? p.pack : '') + p.id; if (!seen.has(k) || p.pack === kept.pack) seen.set(k, p); }
      all = [...seen.values()]; draw();
    };
  }
  const search = () => { finder ??= makeFinder(); finder().catch(report); };

  const ICONS = {
    toggle: ['Visualizer (V)', '<path d="M4 10v4M8 6v12M12 3v18M16 7v10M20 10v4"/>'],
    random: ['Another preset (R; ↓ for the next, P for another pack, S to search)', '<path d="M12 3l1.8 5.2L19 10l-5.2 1.8L12 17l-1.8-5.2L5 10l5.2-1.8zM19 16v5M16.5 18.5h5"/>'],
    fill: ['Fill the window (F, Esc to leave; ? for all keys)', '<path d="M8 3H3v5M16 3h5v5M8 21H3v-5M16 21h5v-5"/>'],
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
    const label = document.createElement('div'); label.id = 'viz-fps'; label.hidden = true;
    const name = document.createElement('div'); name.id = 'viz-name'; name.setAttribute('role', 'status');
    const lines = document.createElement('div'), title = document.createElement('div'), artist = document.createElement('div');
    lines.id = 'viz-lines'; title.id = 'viz-title'; artist.id = 'viz-artist'; title.hidden = artist.hidden = true; lines.append(name, title, artist);
    const time = document.createElement('div'); time.id = 'viz-clock'; time.hidden = true; $('#fp-art').append(label, lines, time);
    $('#fp-art').addEventListener('dblclick', () => { if (on) setFill(!fill); });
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
    const why = await why0; $('[data-vz=why]', card).textContent = why || (failure && `It stopped: ${failure}`) || note; $('[data-vz=why]', card).hidden = !(why || failure || note);
    $('[data-vz=form]', card).hidden = !!why; if (why) return;
    const pack = $('[data-vz=pack]', card), preset = $('[data-vz=name]', card);
    if (!pack.options.length) for (const p of engine.packs) pack.add(new Option(PACKS[p], p));
    pack.value = kept.pack; pack.closest('label').hidden = engine.packs.length < 2;
    const all = await list(kept.pack).catch(() => []);
    if (preset.dataset.pack !== kept.pack) { preset.replaceChildren(...all.map((p) => new Option(p.title, p.id))); preset.dataset.pack = kept.pack; }
    preset.value = kept.name;
    if (document.activeElement !== $('[data-vz=city]', card)) $('[data-vz=city]', card).value = kept.city;
    for (const k of ['quality', 'change']) $(`[data-vz=${k}]`, card).value = kept[k];
    for (const k of ['on', 'limit', 'fps', 'text']) $(`[data-vz=${k}]`, card).checked = kept[k];
  }
  document.addEventListener('change', async (e) => {
    const k = e.target.dataset?.vz, v = e.target.type === 'checkbox' ? e.target.checked : e.target.value; if (!k) return;
    if (k === 'on') turn(v);
    else if (k === 'pack') showPack(v).catch(report);
    else if (k === 'city') keep({ city: v.trim() });
    else if (k === 'name') show(kept.pack, v).catch(report);
    else { keep({ [k]: k === 'change' && +v ? +v : v }); if (ready) engine.options(); }
  });

  let why0 = Promise.resolve('');
  window.BeeSonicViz = { menu, turn, show, get state() { return { on, fill, ready: !!ready, seen: seenNow, failure, context: ctx && ctx.state, ...kept, on }; } };
  (async () => {
    if (!window.BeeSonic || !$('#fp-art')) return;
    why0 = missing().then(async (why) => { if (!why) await settle(); return why; }); document.body.addEventListener('htmx:afterSettle', drawSettings); drawSettings();
    if (!await why0) buttons();
  })();
})();
