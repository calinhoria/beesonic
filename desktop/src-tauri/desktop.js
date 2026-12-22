// Runs in the server's player page: hands its sound and the cover's place to the app, which draws there.
(() => {
  'use strict';
  if (window.top !== window || !/^https?:$/.test(location.protocol) || location.hostname === 'tauri.localhost') return;
  const invoke = (c, a, o) => window.__TAURI_INTERNALS__.invoke(c, a, o);
  const FRAMES = 8192; // what an analyser keeps: a page that is held up for 0.17 s loses nothing
  let ctx = null, taps = [], last = 0, on = false, placed = '', song = 0, failures = 0;

  // The picture is wide: while it is on, the cover's box is too, as wide as the column and the window's height allow.
  const WIDE = 'min(100%, calc(max(7rem, 100dvh - 25rem) * 16 / 9))';
  const style = document.createElement('style');
  style.textContent = `#fullplayer.viz #fp-art { aspect-ratio: 16 / 9; max-width: ${WIDE} }
    @media (max-width: 1023px) { #fullplayer.viz .fp-now > :last-child { max-width: ${WIDE} } }`;
  document.addEventListener('DOMContentLoaded', () => document.head.append(style));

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
    document.querySelector('#fullplayer')?.classList.toggle('viz', on && window.BeeSonic.here);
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
    if (seen && ctx.state === 'running') sound(); else if (ctx) last = ctx.currentTime;
  }
  window.BeeSonicViz = {
    get supported() { return !!window.BeeSonic; },
    turn(want) { if (want === on || !window.BeeSonic) return; on = want; if (on) listen(); else place(); },
    show: async (pack, name) => { await invoke('viz_show', { pack, name }); placed = ''; },
    /** Loudest sample the first element's tap holds, before any correction. */
    get raw() { return Math.max(...taps.map((t) => { t.sides[0].getFloatTimeDomainData(t.data[0]); return t.data[0].reduce((m, v) => Math.max(m, Math.abs(v)), 0); })); },
    get state() { return { on, context: ctx && ctx.state, rate: ctx && ctx.sampleRate, placed, failures }; },
  };
  requestAnimationFrame(frame);
})();
