
;(() => { // self-test: signs in, plays, and reports; only in probe builds
  if (location.protocol === 'tauri:') { // the start page, as somebody would fill it in
    addEventListener('load', () => setTimeout(() => { document.querySelector('#url').value = '192.168.1.120:14533'; document.querySelector('form').requestSubmit(); }, 500));
    return;
  }
  if (!/^https?:$/.test(location.protocol)) return;
  const say = (t) => window.__TAURI_INTERNALS__.invoke('viz_report', { text: typeof t === 'string' ? t : JSON.stringify(t) }).catch(() => {});
  const wait = (ms) => new Promise((r) => setTimeout(r, ms)), $ = (s) => document.querySelector(s);
  for (const k of ['click', 'keydown']) addEventListener(k, (e) => { if (e.isTrusted) say(`a person: ${k} ${e.target.closest?.('button')?.title || ''}`); }, true);
  addEventListener('error', (e) => say('page error: ' + e.message));
  addEventListener('unhandledrejection', (e) => say('page rejection: ' + e.reason));
  addEventListener('load', async () => {
    try {
      if (location.protocol === 'https:') { // somebody's real server: only whether the app can be reached from it
        const call = (n) => window.__TAURI_INTERNALS__.invoke('viz_sound', new Int16Array(1600).buffer, { headers: { rate: '48000' } });
        const began = performance.now(); let bad = 0; for (let i = 0; i < 120; i++) await call().catch(() => { bad++; });
        say({ https: location.pathname, secure: isSecureContext, msEach: (performance.now() - began) / 120, bad, themes: (await window.__TAURI_INTERNALS__.invoke('viz_list', { pack: 'themes' })).length });
        await wait(300); return say('done');
      }
      if (location.pathname === '/login') {
        $('input[type=password]').value = 'probe-only'; $('input:not([type=password]):not([type=hidden])').value = 'admin';
        return $('form').requestSubmit();
      }
      if (location.pathname !== '/albums') { location.href = '/albums'; return; }
      if (sessionStorage.probed) return; sessionStorage.probed = 1;
      await wait(1500);
      const V = window.BeeSonicViz, heard = () => window.BeeSonic.audio.map((a) => [a.paused ? 'paused' : 'plays', +a.currentTime.toFixed(2), +a.volume.toFixed(2)]);
      say({ secure: isSecureContext, worklet: typeof AudioWorkletNode, webgpu: !!navigator.gpu, hook: !!window.BeeSonic });
      const vol = $('#pl-vol'); vol.value = 5; vol.dispatchEvent(new Event('input', { bubbles: true })); vol.dispatchEvent(new Event('change', { bubbles: true }));
      await wait(500);
      const play = $('[data-action=play-ref][data-ref^="album:"]'); if (!play) throw 'no album on the page'; play.click();
      await wait(2500); say({ before: heard() });
      $('#player').click();
      await wait(600); V.turn(true);
      const N = window.BeeSonicNative, state = () => ({ ...V.state, placed: N.state.placed, lost: N.state.failures }), set = async (k, v) => { const e = document.querySelector(`[data-vz=${k}]`); if (e.type === 'checkbox') e.checked = v; else e.value = v; e.dispatchEvent(new Event('change', { bubbles: true })); await wait(300); };
      await wait(1500); say({ buttons: [...document.querySelectorAll('[data-viz]')].map((b) => b.dataset.viz + (b.offsetWidth ? '' : ' hidden')), state: state() }); say('shot n1'); await wait(1200);
      $('#fp-close').click(); $('a[href$="/settings"]').click(); await wait(1500); await set('fps', true); await set('quality', 'low'); say({ packs: document.querySelectorAll('[data-vz=pack] option').length, themes: document.querySelectorAll('[data-vz=name] option').length }); say('shot n5'); await wait(1200);
      $('#pl-title').click(); await V.menu('preset:themes/cabin'); await wait(2500); say({ cabin: state() }); say('shot n2'); await wait(1200);
      await V.menu('viz:next'); say({ next: V.state.name }); await V.menu('viz:back'); say({ back: V.state.name }); await V.menu('viz:random'); say({ random: V.state.name }); const key = async (k) => { document.body.dispatchEvent(new KeyboardEvent('keydown', { key: k, bubbles: true, cancelable: true })); await wait(400); return V.state.name; }; say({ keys: [await key('ArrowDown'), await key('ArrowUp'), await key('p'), await key('ArrowUp')] }); say('shot n7'); await wait(1200);
      const milk = await N.list('milkdrop'); say({ milk: milk.length });
      await V.menu('preset:milkdrop/' + milk[3].id); if (!V.state.text) await key('t'); await wait(500); say('shot n9'); await wait(1200); await V.menu('viz:fill'); await wait(1000); say('shot n8'); await wait(2500); say({ filled: state() }); say('shot n3'); await wait(1200);
      await (async () => { const o = { height: 1080, limit: true, fps: true }; await N.options(o); })(); await wait(2500); say('shot n6'); await wait(1200);
      document.body.dispatchEvent(new KeyboardEvent('keydown', { key: 'Escape', bubbles: true })); await wait(400); say({ escaped: N.state.placed, open: !$('#fullplayer').classList.contains('hidden') });
      V.turn(false); await wait(500); say('shot off'); await wait(500);
    } catch (e) { say('probe failed: ' + e); }
    say('done');
  });
})();
