// Runs in the server's player page: gives its visualizer script (server/web/static/viz.js) the app's engines, which draw
// on top of the page.
(() => {
  'use strict';
  if (window.top !== window || !/^https?:$/.test(location.protocol) || location.hostname === 'tauri.localhost') return;
  const invoke = (c, a, o) => window.__TAURI_INTERNALS__.invoke(c, a, o);
  const state = { placed: '', failures: 0 }, lost = () => { state.failures++; };
  window.BeeSonicNative = Object.freeze({
    state,
    /** [{ id, title }] of 'themes', 'milkdrop' or 'milkdrop-full'. */
    list: (pack) => invoke('viz_list', { pack }),
    show: async (pack, name) => { await invoke('viz_show', { pack, name }); state.placed = ''; },
    /** Where the picture goes, in CSS pixels, or null. Asked for every frame, sent when it changes. */
    place(rect) {
      const key = JSON.stringify(rect); if (key === state.placed) return;
      state.placed = key; invoke('viz_place', { rect }).catch(() => { state.placed = ''; });
    },
    /** Interleaved stereo Int16Array, each sample once. */
    sound(pcm, rate) { invoke('viz_sound', pcm.buffer, { headers: { rate: String(rate) } }).catch(lost); },
    async song({ title, artist, album, seconds }, cover) {
      await invoke('viz_song', { song: { title, artist, album, seconds } }).catch(lost);
      if (cover) await invoke('viz_cover', cover.buffer).catch(lost);
    },
    position(seconds) { invoke('viz_position', { seconds }).catch(lost); },
    /** `height` of the picture at most, `limit` to 30 frames a second, `fps` shows them. */
    options: (options) => invoke('viz_options', { options }).catch(lost),
    /** A few words on the picture, until told ''. */
    name: (text) => invoke('viz_name', { text }).catch(lost),
    /** The song, and the time and temperature, kept on the picture; empty takes them away. */
    caption: (title, artist, clock = '') => invoke('viz_caption', { title, artist, clock }).catch(lost),
  });
})();
