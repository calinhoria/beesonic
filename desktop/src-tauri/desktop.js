// Runs in the server's player page: hands its sound and the cover's place to the app, which draws there.
(() => {
  'use strict';
  if (window.top !== window || !/^https?:$/.test(location.protocol) || location.hostname === 'tauri.localhost') return;
  const invoke = (c, a, o) => window.__TAURI_INTERNALS__.invoke(c, a, o);
  const FRAMES = 8192; // what an analyser keeps: a page that is held up for 0.17 s loses nothing
  let ctx = null, taps = [], last = 0, on = false, placed = '', song = 0, failures = 0, fill = false, woken = 0;

  // The picture is wide: while it is on, the cover's box is too, as wide as the column and the window's height allow.
  const WIDE = 'min(100%, calc(max(7rem, 100dvh - 25rem) * 16 / 9))';
  const style = document.createElement('style');
  style.textContent = `#fullplayer.viz #fp-art { aspect-ratio: 16 / 9; max-width: ${WIDE} }
    #fullplayer.viz.vizfill #fp-art { position: fixed; inset: 0; z-index: 50; max-width: none; width: 100vw; height: 100vh; aspect-ratio: auto; border-radius: 0 }
    @media (max-width: 1023px) { #fullplayer.viz .fp-now > :last-child { max-width: ${WIDE} } }`;
  document.addEventListener('DOMContentLoaded', () => { document.head.append(style); buttons(); });

  /** One audio element, split into left and right. What it plays still goes to the speakers. */
  function tap(el) {
    const source = ctx.createMediaElementSource(el), split = ctx.createChannelSplitter(2);
    source.connect(ctx.destination); source.connect(split);
    const sides = [0, 1].map((side) => { const a = ctx.createAnalyser(); a.fftSize = FRAMES; split.connect(a, side); return a; });
    return { el, sides, data: [new Float32Array(FRAMES), new Float32Array(FRAMES)] };
  }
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
    invoke('viz_sound', out.buffer, { headers: { rate: String(ctx.sampleRate) } }).catch(() => { failures++; });
  }
  /** The cover's place, or nothing while it cannot be seen or something of the page lies over it. */
  function place() {
    const player = document.querySelector('#fullplayer');
    if (!on || !window.BeeSonic.here || player?.classList.contains('hidden')) fill = false;
    player?.classList.toggle('viz', on && window.BeeSonic.here); player?.classList.toggle('vizfill', fill);
    const box = document.querySelector('#fp-art'), r = box && box.getBoundingClientRect();
    let rect = null;
    if (on && window.BeeSonic.here && r && r.width > 0) {
      const steps = [0.02, 0.25, 0.5, 0.75, 0.98], points = steps.flatMap((x) => steps.map((y) => [x, y]));
      const clear = points.every(([x, y]) => { const el = document.elementFromPoint(r.left + r.width * x, r.top + r.height * y); return el && box.contains(el); });
      if (clear) rect = { x: r.left, y: r.top, width: r.width, height: r.height, page: innerHeight };
    }
    const key = JSON.stringify(rect);
    if (key !== placed) { placed = key; invoke('viz_place', { rect }).catch(() => { placed = ''; }); }
    return rect;
  }
  function frame() {
    requestAnimationFrame(frame);
    if (!on) return;
    const seen = place(), now = window.BeeSonic.song;
    if (now && now.id !== song) { song = now.id; invoke('viz_song', { song: { title: now.title, artist: now.artist, album: now.album, seconds: Math.round(now.seconds) } }); }
    // The players' sound goes through here: it must not stay stopped after a call or another sound device.
    if (ctx.state !== 'running' && Date.now() - woken > 1000) { woken = Date.now(); ctx.resume().catch(() => {}); }
    if (seen && ctx.state === 'running') sound(); else last = ctx.currentTime;
  }
  // ---- choosing ----
  const kept = (() => { try { return JSON.parse(localStorage.desktopViz) || {}; } catch { return {}; } })();
  const keep = (x) => { Object.assign(kept, x); try { localStorage.desktopViz = JSON.stringify(kept); } catch { /* full or off */ } };
  let shown = false; // the kept preset was sent to the app
  function turn(want) {
    if (want === on || !window.BeeSonic) return;
    on = want; keep({ on });
    if (on) { listen(); if (!shown && kept.name) show(kept.pack, kept.name).catch(() => {}); } else place();
    drawButtons();
  }
  async function show(pack, name) { shown = true; await invoke('viz_show', { pack, name }); keep({ pack, name }); placed = ''; }
  async function step(by) {
    const pack = kept.pack || 'themes', list = await invoke('viz_list', { pack }); if (!list.length) return;
    const at = list.indexOf(kept.name || 'boombox-neon');
    const to = by ? (at + by + list.length) % list.length : (at + 1 + Math.floor(Math.random() * (list.length - 1))) % list.length;
    await show(pack, list[to]);
  }
  function openPlayer() { if (document.querySelector('#fullplayer')?.classList.contains('hidden')) document.querySelector('#player')?.click(); }
  async function menu(id) {
    if (!window.BeeSonic) { if (document.querySelector('#player')) alert('The visualizer needs a newer BeeSonic server.'); return; }
    if (id === 'viz:toggle') { turn(!on); if (on) openPlayer(); return; }
    openPlayer(); turn(true);
    if (id === 'viz:fill') { fill = !fill; return; }
    if (id.startsWith('preset:')) { const cut = id.indexOf('/'); await show(id.slice(7, cut), id.slice(cut + 1)); return; }
    await step({ 'viz:next': 1, 'viz:back': -1 }[id] || 0);
  }
  const ICONS = {
    toggle: ['Visualizer', '<path d="M4 10v4M8 6v12M12 3v18M16 7v10M20 10v4"/>'],
    random: ['Another preset', '<path d="M12 3l1.8 5.2L19 10l-5.2 1.8L12 17l-1.8-5.2L5 10l5.2-1.8zM19 16v5M16.5 18.5h5"/>'],
    fill: ['Fill the window (Esc to leave)', '<path d="M8 3H3v5M16 3h5v5M8 21H3v-5M16 21h5v-5"/>'],
  };
  /** Next to the device picker, below the picture. */
  function buttons() {
    const beside = document.querySelector('#fp-devices-btn')?.parentElement; if (!beside || !window.BeeSonic && !document.querySelector('#fullplayer')) return;
    const row = document.createElement('div'); row.id = 'viz-buttons'; row.style.cssText = 'display:flex;flex-shrink:0';
    for (const [id, [label, path]] of Object.entries(ICONS)) {
      const b = document.createElement('button'); b.type = 'button'; b.className = 'ctl'; b.dataset.viz = id; b.title = label; b.setAttribute('aria-label', label);
      b.innerHTML = `<svg width="20" height="20" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2" stroke-linecap="round" stroke-linejoin="round" aria-hidden="true">${path}</svg>`;
      b.onclick = () => menu('viz:' + id); row.append(b);
    }
    beside.after(row); drawButtons();
    document.querySelector('#fp-art').addEventListener('dblclick', () => { if (on) fill = !fill; });
    // The page may only start sound after a click or a key, so a visualizer that was on comes back with the first one.
    if (kept.on) for (const e of ['click', 'keydown']) addEventListener(e, () => { if (kept.on) turn(true); }, { once: true });
  }
  function drawButtons() {
    for (const b of document.querySelectorAll('[data-viz]')) {
      const main = b.dataset.viz === 'toggle'; b.style.display = main || on ? '' : 'none';
      if (main) { b.classList.toggle('on', on); b.setAttribute('aria-pressed', on); }
    }
  }
  addEventListener('keydown', (e) => { if (e.key === 'Escape' && fill) { fill = false; e.preventDefault(); e.stopImmediatePropagation(); } }, true);
  window.BeeSonicViz = {
    get supported() { return !!window.BeeSonic; },
    turn, show, menu,
    /** Loudest sample the first element's tap holds, before any correction. */
    get raw() { return Math.max(...taps.map((t) => { t.sides[0].getFloatTimeDomainData(t.data[0]); return t.data[0].reduce((m, v) => Math.max(m, Math.abs(v)), 0); })); },
    get state() { return { on, fill, preset: kept.name, context: ctx && ctx.state, rate: ctx && ctx.sampleRate, placed, failures }; },
  };
  requestAnimationFrame(frame);
})();
