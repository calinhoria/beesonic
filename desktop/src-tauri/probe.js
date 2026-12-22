
;(() => { // self-test: signs in, plays, and reports; only in probe builds
  if (!/^https?:$/.test(location.protocol)) return;
  const say = (t) => window.__TAURI_INTERNALS__.invoke('viz_report', { text: typeof t === 'string' ? t : JSON.stringify(t) }).catch(() => {});
  const wait = (ms) => new Promise((r) => setTimeout(r, ms)), $ = (s) => document.querySelector(s);
  addEventListener('error', (e) => say('page error: ' + e.message));
  addEventListener('unhandledrejection', (e) => say('page rejection: ' + e.reason));
  addEventListener('load', async () => {
    try {
      if (location.pathname === '/login') {
        $('input[type=password]').value = 'probe-only'; $('input:not([type=password]):not([type=hidden])').value = 'admin';
        return $('form').requestSubmit();
      }
      if (location.pathname !== '/albums') { location.href = '/albums'; return; }
      if (sessionStorage.probed) return; sessionStorage.probed = 1;
      await wait(1500);
      const V = window.BeeSonicViz, heard = () => window.BeeSonic.audio.map((a) => [a.paused ? 'paused' : 'plays', +a.currentTime.toFixed(2), +a.volume.toFixed(2)]);
      say({ secure: isSecureContext, worklet: typeof AudioWorkletNode, webgpu: !!navigator.gpu, hook: V.supported });
      const vol = $('#pl-vol'); vol.value = 5; vol.dispatchEvent(new Event('input', { bubbles: true })); vol.dispatchEvent(new Event('change', { bubbles: true }));
      await wait(500);
      const play = $('[data-action=play-ref][data-ref^="album:"]'); if (!play) throw 'no album on the page'; play.click();
      await wait(2500); say({ before: heard() });
      $('#player').click();
      await wait(600); V.turn(true);
      // a second device of the same account, a laptop
      const other = new WebSocket(`ws://${location.host}/ws?device=probe2&name=Kitchen%20laptop&type=web`), got = { volume: null };
      other.onmessage = (e) => { const m = JSON.parse(e.data); const s = m.s || m; if (typeof s.volume === 'number') got.volume = s.volume; };
      await new Promise((r) => { other.onopen = r; }); await wait(600);
      const remote = (c, x) => other.send(JSON.stringify({ t: 'cmd', c, ...x })), sliders = () => [+$('#pl-vol').value, +$('#fp-vol').value, window.BeeSonic.audio[0].volume];
      const fv = $('#fp-vol'); fv.focus(); fv.value = 6; fv.dispatchEvent(new Event('input', { bubbles: true })); await wait(1500);
      say({ movedHere: sliders(), otherSees: got.volume, focused: document.activeElement.id });
      remote('volume', { vol: 3 }); await wait(500); say({ remote3: sliders() });
      fv.dispatchEvent(new Event('pointerdown')); fv.value = 8; fv.dispatchEvent(new Event('input', { bubbles: true })); remote('volume', { vol: 2 }); await wait(1300); say({ whileDragging: sliders() });
      window.dispatchEvent(new Event('pointerup')); await wait(200); say({ afterDragging: sliders(), otherSees: got.volume });
      remote('volume', { vol: 4 }); await wait(300);
      $('#fp-devices-btn').click(); await wait(500);
      say({ menu: $('#fp-devices').innerText.split('\n').filter(Boolean), label: $('#fp-device').textContent, picture: V.state.placed }); say('shot d1'); await wait(1500);
      [...document.querySelectorAll('#fp-devices button')].find((x) => x.textContent.includes('Kitchen')).click(); await wait(900);
      say({ moved: $('#fp-device').textContent, here: window.BeeSonic.here, picture: V.state.placed, menuHidden: $('#fp-devices').classList.contains('hidden') }); say('shot d2'); await wait(1500);
      remote('volume', { vol: 70 }); await wait(400); say({ away70: sliders() }); remote('volume', { vol: 4 }); await wait(400);
      $('#fp-devices-btn').click(); await wait(200); 
      document.body.dispatchEvent(new KeyboardEvent('keydown', { key: 'Escape', bubbles: true })); await wait(200);
      say({ escape: [$('#fp-devices').classList.contains('hidden'), !$('#fullplayer').classList.contains('hidden')] });
      $('#fp-devices-btn').click(); [...document.querySelectorAll('#fp-devices button')].find((x) => x.textContent.includes('this device')).click(); await wait(1500);
      say({ back: $('#fp-device').textContent, here: window.BeeSonic.here, picture: V.state.placed });
      for (const [w, h] of [[900, 700], [480, 700], [1100, 560]]) { say(`resize ${w} ${h}`); await wait(1000); const f = $('#fullplayer'), n = $('.fp-now'), v = $('#fp-vol').getBoundingClientRect(); say({ size: [innerWidth, innerHeight], volumeBottom: v.bottom, column: [n.clientHeight, n.scrollHeight], x: ['#fullplayer > .max-w-6xl', '.fp-now', '#fp-art', '#fp-title', '#fp-play', '#fp-vol'].map((q) => { const e = $(q), r = e && e.getBoundingClientRect(); return r && [q, Math.round(r.left), Math.round(r.right), e.scrollLeft]; }), anim: document.getAnimations().filter((a) => a.playState === 'running').length }); say(`shot d${w}`); await wait(1300); }
      other.close();
      V.turn(false); await wait(500); say('shot off'); await wait(500);
    } catch (e) { say('probe failed: ' + e); }
    say('done');
  });
})();
