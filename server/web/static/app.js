/* beesonic web player: Spotify-Connect-style sync over WebSocket + small UI glue for htmx. */
(() => {
  'use strict';
  const B = document.documentElement.dataset.base || '';
  const path = () => location.pathname.slice(B.length) || '/';
  const $ = (s, r = document) => r.querySelector(s);
  const $$ = (s, r = document) => Array.from(r.querySelectorAll(s));
  // Two audio elements, so that one song can fade into the next: `audio` is the one being heard, `spare` loads the
  // next song. They swap at each crossfade.
  let audio = $('#audio'), spare = new Audio();
  spare.preload = 'auto';
  const devId = sessionStorage.getItem('cbDev') || (() => { const v = Math.random().toString(36).slice(2, 10); sessionStorage.setItem('cbDev', v); return v; })();
  // The queue panel lists the session this tab has joined, if it has: the server tells by the device.
  document.addEventListener('htmx:configRequest', (e) => { if (/\/ui\/queue$/.test(e.detail.path)) e.detail.parameters.device = devId; });
  const fmt = (ms) => { const s = Math.max(0, Math.floor(ms / 1000)); const h = Math.floor(s / 3600), m = Math.floor(s % 3600 / 60), x = s % 60; return (h ? h + ':' + String(m).padStart(2, '0') : m) + ':' + String(x).padStart(2, '0'); };

  function deviceName() {
    const ua = navigator.userAgent;
    const b = /Edg\//.test(ua) ? 'Edge' : /Firefox\//.test(ua) ? 'Firefox' : /Chrome\//.test(ua) ? 'Chrome' : /Safari\//.test(ua) ? 'Safari' : 'Browser';
    const o = /iPhone|iPad/.test(ua) ? 'iOS' : /Android/.test(ua) ? 'Android' : /Mac/.test(ua) ? 'Mac' : /Windows/.test(ua) ? 'Windows' : /Linux/.test(ua) ? 'Linux' : '';
    return o ? `${b} on ${o}` : b;
  }
  const isPhone = /iPhone|Android.*Mobile/.test(navigator.userAgent);

  // ---------- toasts ----------
  function toast(msg) {
    const box = $('#toasts'); if (!box) return;
    // A popover shown last sits above an open dialog (quick search, playlist picker), so the toast is seen there too.
    if (box.showPopover) { try { if (box.matches(':popover-open')) box.hidePopover(); box.showPopover(); } catch { /* no popover support */ } }
    const el = document.createElement('div');
    el.className = 'pointer-events-auto rounded-full border border-white/10 bg-zinc-800/95 px-4 py-2 text-sm text-zinc-100 shadow-xl shadow-black/40 backdrop-blur transition-all duration-200 ease-out';
    el.style.opacity = '0'; el.style.transform = 'translateY(8px)';
    el.textContent = msg; box.appendChild(el);
    requestAnimationFrame(() => { el.style.opacity = '1'; el.style.transform = 'none'; });
    setTimeout(() => { el.style.opacity = '0'; setTimeout(() => el.remove(), 250); }, 2600);
  }

  // ---------- state ----------
  let st = null, devices = [], offset = 0, bestRtt = Infinity, ws = null, tries = 0, connected = false;
  let srcId = 0, pendingSeek = null, blocked = false, ignorePauseUntil = 0, lastProgress = 0, errStreak = 0, lastQueueSig = '', dragging = false, seekSeen = 0, seekHold = null;
  const serverNow = () => Date.now() + offset;
  const dur = () => (st && st.track && st.track.dur ? st.track.dur * 1000 : 0);
  function position() {
    if (!st) return 0;
    let p = st.posMs;
    if (st.playing) {
      const elapsed = serverNow() - st.ts;
      p += st.active?.startsWith('speaker-linkplay-') ? Math.max(0, Math.min(1000, elapsed)) : elapsed;
    }
    const d = dur(); return d ? Math.min(Math.max(p, 0), d) : Math.max(p, 0);
  }

  // ---------- websocket ----------
  function send(o) { if (ws && ws.readyState === 1) { ws.send(JSON.stringify(o)); return true; } return false; }
  function cmd(c, extra) { if (!send(Object.assign({ t: 'cmd', c }, extra))) toast('Offline — reconnecting…'); }

  function connect() {
    const proto = location.protocol === 'https:' ? 'wss' : 'ws';
    ws = new WebSocket(`${proto}://${location.host}${B}/ws?device=${devId}&name=${encodeURIComponent(deviceName())}&type=${isPhone ? 'phone' : 'web'}`);
    ws.onopen = () => { tries = 0; connected = true; bestRtt = Infinity; for (let i = 0; i < 4; i++) setTimeout(() => send({ t: 'ping', client: Date.now() }), i * 250); };
    ws.onmessage = (e) => { let m; try { m = JSON.parse(e.data); } catch { return; } handle(m); };
    ws.onclose = () => {
      connected = false;
      if (st && st.active === devId) {
        st = { ...st, posMs: position(), playing: false, active: '' };
        syncAudio(false);
        renderPlayer();
      }
      renderStatus();
      setTimeout(connect, Math.min(15000, 400 * 2 ** tries++) + Math.random() * 300);
    };
    ws.onerror = () => ws.close();
  }

  // Verify LAN reachability even when this tab uses the public HTTPS address.
  // Never send cookies or follow redirects to the private endpoint.
  async function checkLAN(url, socket) {
    try {
      const response = await fetch(url, { targetAddressSpace: 'local', credentials: 'omit',
        redirect: 'error', referrerPolicy: 'no-referrer', cache: 'no-store', signal: AbortSignal.timeout(30000) });
      const proof = response.ok && await response.text();
      if (socket === ws && /^[0-9a-f]{64}$/.test(proof)) send({ t: 'lan', device: proof });
    } catch { /* Away from home or local network access denied. */ }
  }

  function handle(m) {
    switch (m.t) {
      case 'lan': checkLAN(m.url, ws); break;
      case 'hello': offset = m.now - Date.now(); break;
      case 'pong': { const rtt = Date.now() - m.client; if (rtt < bestRtt) { bestRtt = rtt; offset = m.now + rtt / 2 - Date.now(); } break; }
      case 'state': applyState(m.s); break;
      case 'devices': devices = m.d; renderDevices(); renderStatus(); break;
      case 'scan': renderScan(m.s); break;
      case 'yt': ytEvent(m); break;
      case 'dl': dlChanged(); break;
      case 'ytadd': ytAddEvent(m); break;
      case 'searches': searchesChanged(); break;
      case 'takeover': send({ t: 'cmd', c: 'takeanswer', rid: m.rid, on: confirm(`${m.from} asks for ${m.tv}. Give it?`) }); break;
      case 'takeresult': toast(m.ok ? `${m.tv} is yours` : m.why === 'asked' ? `You have asked for ${m.tv} already` : m.why === 'away' ? `Nobody is on to answer for ${m.tv}` : m.why === 'timeout' ? `No answer about ${m.tv}` : m.why === 'gone' ? `${m.tv} has changed hands` : `${m.tv} was not given`); break;
    }
  }

  // ---------- YouTube download progress (pushed over the websocket) ----------
  const ytSt = {}; // video id -> {st, p}
  const ytBySong = {}; // song id -> {st, p}
  let ytAdding = false;
  const SPIN = '<svg class="size-3.5 animate-spin text-zinc-400" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="3"><circle cx="12" cy="12" r="9" opacity=".25"/><path d="M21 12a9 9 0 0 0-9-9" stroke-linecap="round"/></svg>';
  const CHECK = '<svg class="size-4 text-violet-300" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2.5" stroke-linecap="round" stroke-linejoin="round"><path d="M20 6 9 17l-5-5"/></svg>';
  function ytPaint(el) {
    const id = el.dataset.ytid; const s = ytSt[id];
    const lib = el.dataset.lib === '1';
    const stt = s ? s.st : (el.dataset.st || '');
    const p = s ? s.p : parseFloat(el.dataset.p || '0');
    let h = '';
    if (stt === 'downloading' || stt === 'converting') {
      const w = stt === 'converting' ? 100 : Math.max(2, Math.min(100, p));
      h = `<span class="h-1 w-12 overflow-hidden rounded-full bg-white/10"><span class="block h-full rounded-full bg-violet-400 transition-[width] duration-300" style="width:${w}%"></span></span><span class="w-7 text-right">${stt === 'converting' ? '…' : Math.round(p) + '%'}</span>`;
    } else if (stt === 'queued') h = SPIN;
    else if (lib || stt === 'done') h = CHECK;
    else if (ytAdding) h = SPIN;
    el.innerHTML = h;
    // nothing to download for a song that is here or on its way
    const dl = el.parentElement.querySelector('.ytdl');
    if (dl) dl.classList.toggle('invisible', lib || ytAdding || ['queued', 'downloading', 'converting', 'done'].includes(stt));
  }
  function ytPaintAll() { $$('.ytst').forEach(ytPaint); }
  function ytPlayerBar() {
    const bar = $('#pl-ytprog'), lbl = $('#pl-ytlbl'); if (!bar || !lbl) return;
    const s = st && st.track ? ytBySong[st.track.id] : null;
    if (s && s.st !== 'done' && s.st !== 'error') {
      const pct = s.st === 'converting' ? 100 : s.p;
      bar.classList.remove('hidden'); bar.firstElementChild.style.width = pct + '%';
      lbl.classList.remove('hidden'); lbl.textContent = s.st === 'queued' ? 'Waiting to download…' : s.st === 'converting' ? 'Finishing…' : 'Downloading ' + Math.round(s.p) + '%';
    } else { bar.classList.add('hidden'); lbl.classList.add('hidden'); }
  }
  function ytEvent(m) {
    if (m.st === 'done' || m.st === 'error') {
      ytSt[m.id] = { st: m.st, p: 100 }; if (m.sid) delete ytBySong[m.sid];
      $$(`.ytst[data-ytid="${m.id}"]`).forEach((el) => { if (m.st === 'done') el.dataset.lib = '1'; });
    } else { ytSt[m.id] = { st: m.st, p: m.p }; if (m.sid) ytBySong[m.sid] = { st: m.st, p: m.p }; }
    $$(`.ytst[data-ytid="${m.id}"]`).forEach(ytPaint);
    ytPlayerBar();
    dlEvent(m);
  }
  // Downloads page: a song's progress moves its item's bar; any queue change ("dl") reloads the lists, keeping
  // expanded playlists open.
  let dlReload = 0;
  function dlEvent(m) {
    if (!$('#dl-root') || !m.item) return;
    const row = $(`[data-dl-item="${m.item}"]`); if (!row || m.st === 'done' || m.st === 'error') return;
    const bar = $('[data-dl-bar]', row), lbl = $('[data-dl-lbl]', row);
    if (bar) bar.style.width = (m.st === 'converting' ? 100 : m.p) + '%';
    if (lbl) lbl.textContent = m.st === 'queued' ? 'Waiting' : m.st === 'converting' ? 'Finishing' : Math.round(m.p) + '%';
    const tl = $(`[data-dl-track="${m.id}"] [data-dl-tlbl]`, row); if (tl) tl.textContent = m.st === 'converting' ? '…' : Math.round(m.p) + '%';
    const t = $(`[data-dl-track="${m.id}"] span:nth-child(2)`, row), cur = $('[data-dl-cur]', row);
    if (t && cur) cur.textContent = t.textContent;
  }
  function dlChanged() {
    if (!$('#dl-root')) return;
    clearTimeout(dlReload);
    dlReload = setTimeout(() => {
      if (!$('#dl-root')) return;
      const open = $$('[data-dl-item] details[open]').map((d) => d.closest('[data-dl-item]').dataset.dlItem);
      htmx.ajax('GET', B + '/downloads', { target: '#dl-root', select: '#dl-root', swap: 'outerHTML' }).then(() => {
        for (const id of open) { const d = $(`[data-dl-item="${id}"] details`); if (d) d.open = true; }
      });
    }, 300);
  }
  function ytAddEvent(m) {
    const el = $('#ytadd'); if (!el || el.dataset.pid !== m.id) return;
    ytAdding = m.state === 'running';
    const ab = $('#ytadd-btn'); if (ab) ab.hidden = !m.songs && (m.state === 'running' || m.state === 'paused' || m.state === 'done');
    if (m.state === 'running') el.textContent = `${m.songs ? 'Downloading' : 'Adding to library'}… ${m.done} / ${m.total}`;
    else if (m.state === 'paused') el.textContent = `Download paused · ${m.done} / ${m.total}`;
    else if (m.state === 'error') el.innerHTML = '<span class="text-rose-300">Failed: ' + (m.err || '') + '</span>';
    else el.innerHTML = CHECK.replace('size-4', 'inline size-4') + ` ${m.songs ? 'Downloaded' : 'Added to library'} (${m.done} songs)`;
    ytPaintAll();
  }
  document.addEventListener('change', (e) => {
    const bk = e.target.closest('[data-dl-backend]');
    if (bk) { rest('ytDownloadCtl', { action: 'backend', name: bk.value }).then(() => toast(`Downloads use ${bk.value}`), (er) => toast(er.message)); return; }
    const sel = e.target.closest('[data-dl-par]'); if (!sel) return;
    rest('ytDownloadCtl', { action: 'parallel', n: sel.value }).then(() => toast(`${sel.value} at a time`), (er) => toast(er.message));
  });
  document.addEventListener('DOMContentLoaded', () => { ytAdding = !!$('#ytadd[data-running="1"]'); ytPaintAll(); });
  document.addEventListener('htmx:afterSettle', () => { ytAdding = !!$('#ytadd[data-running="1"]') || ytAdding; ytPaintAll(); });

  // ---------- applying server state ----------
  function applyState(s) {
    const prev = st; st = s;
    const sig = s.queue.join(',') + ':' + s.index; // the whole order, so a reordered queue is redrawn too
    if (sig !== lastQueueSig) { lastQueueSig = sig; refreshQueue(); }
    renderPlayer(); ytPlayerBar();
    syncAudio(!prev || !prev.track || !s.track || prev.track.id !== s.track.id || prev.v + 1 !== s.v && prev.active !== s.active);
    tick(); // the bar was drawn before the audio had moved to the new position
  }

  function seekTo(pos) {
    seekHold = { pos, seek: st ? st.seek : 0, until: Date.now() + 3000 };
    cmd('seek', { pos }); tick();
  }

  function seekAudio(sec) {
    if (audio.readyState >= 1) { try { audio.currentTime = sec; } catch { /* ignore */ } pendingSeek = null; } else pendingSeek = sec;
  }

  function syncAudio(changed) {
    const mine = st.active === devId;
    if (!mine) {
      endFade(); drop(spare); spareId = 0;
      if (srcId) { ignorePauseUntil = Date.now() + 500; drop(audio); srcId = 0; }
      blocked = false; return;
    }
    const t = st.track;
    if (!t) { ignorePauseUntil = Date.now() + 500; audio.pause(); return; }
    if (!fadeTimer) audio.volume = gain();
    if (srcId !== t.id) {
      endFade();
      if (fadesInto(t.id)) { startFade(t.id); return; }
      srcId = t.id; ignorePauseUntil = Date.now() + 800; asked = 0;
      audio.volume = gain();
      seekSeen = st.seek || 0;
      audio.src = streamUrl(t.id); audio.load(); seekAudio(position() / 1000);
    } else if ((st.seek || 0) !== seekSeen || audio.ended) {
      // The position moves only when a command moved it: where this device is, it knows better than the server.
      seekSeen = st.seek || 0;
      seekAudio(position() / 1000);
    }
    if (st.playing) {
      const p = audio.play(); if (p) p.then(() => { blocked = false; errStreak = 0; }).catch((e) => { if (e.name === 'NotAllowedError') { blocked = true; toast('Press play on this device to start audio'); } });
    } else { endFade(); ignorePauseUntil = Date.now() + 500; audio.pause(); }
    prepareNext();
  }

  // ---------- crossfade (taken from tv-dlna) ----------
  // iPhone and iPad do not let a page set the volume: no crossfade there.
  const canFade = (() => { const a = new Audio(); a.volume = 0.5; return a.volume === 0.5; })();
  const CURVES = { // progress 0..1 -> [volume of the old song, volume of the new one]
    linear: (p) => [1 - p, p],
    logarithmic: (p) => [Math.log10(1 + 9 * (1 - p)), Math.log10(1 + 9 * p)],
    exponential: (p) => [(10 ** (1 - p) - 1) / 9, (10 ** p - 1) / 9],
    s_curve: (p) => { const up = 0.5 * (1 - Math.cos(Math.PI * p)); return [1 - up, up]; },
    equal_power: (p) => [Math.sin(Math.PI / 2 * (1 - p)), Math.sin(Math.PI / 2 * p)],
  };
  let spareId = 0, asked = 0, fadeTimer = 0;
  const gain = () => Math.min(1, Math.max(0, st.volume / 100));
  const streamUrl = (id) => `${B}/rest/stream?id=tr_${id}`;
  function drop(el) { el.pause(); el.removeAttribute('src'); el.load(); }
  function nextId() {
    if (!st || !st.track || st.repeat === 'one') return 0;
    const id = st.queue[st.index + 1] || (st.repeat === 'all' ? st.queue[0] : 0);
    return id && id !== st.track.id ? id : 0;
  }
  function prepareNext() {
    if (fadeTimer) return;
    const id = canFade && st.fade > 0 && st.playing ? nextId() : 0;
    if (!id) { if (spareId) { drop(spare); spareId = 0; } return; }
    if (id === spareId) return;
    spareId = id; spare.src = streamUrl(id); spare.load();
  }
  // The new song fades in when it is the one that was loaded ahead, and either the old one reached its last seconds
  // here (which we told the server) or skipping is set to fade too.
  function fadesInto(id) {
    return canFade && st.fade > 0 && st.playing && st.posMs === 0 && id === spareId && spare.readyState >= 3 &&
      srcId && !audio.paused && (asked === srcId || st.fadeNext);
  }
  function startFade(id) {
    const old = audio, oldId = srcId;
    audio = spare; spare = old; srcId = id; spareId = 0; asked = 0; pendingSeek = null;
    const length = st.fade * 1000, curve = CURVES[st.fadeCurve] || CURVES.equal_power, began = performance.now();
    const step = () => {
      const p = Math.min(1, (performance.now() - began) / length), [out, into] = curve(p);
      old.volume = gain() * Math.min(1, Math.max(0, out)); audio.volume = gain() * Math.min(1, Math.max(0, into));
      if (p >= 1) { endFade(); prepareNext(); }
    };
    fadeTimer = setInterval(step, 50);
    audio.currentTime = 0;
    step();
    audio.play().catch(() => { // the browser will not start the second element: go on without fading
      if (srcId !== id) return;
      clearInterval(fadeTimer); fadeTimer = 0;
      spare = audio; audio = old; drop(spare); srcId = oldId; syncAudio(true);
    });
  }
  function endFade() {
    if (!fadeTimer) return;
    clearInterval(fadeTimer); fadeTimer = 0;
    drop(spare);
    audio.volume = gain();
  }
  // In the last seconds of a song the server is asked to move on, and the answer starts the fade.
  setInterval(() => {
    if (!canFade || fadeTimer || !st || !st.fade || !st.playing || st.active !== devId || !st.track || srcId !== st.track.id) return;
    const len = audio.duration;
    if (asked === srcId || !spareId || spare.readyState < 3 || audio.paused || !isFinite(len) || len < st.fade * 2) return;
    if (len - audio.currentTime > st.fade) return;
    if (send({ t: 'ended', song: st.track.id, index: st.index })) asked = srcId;
  }, 100);
  function renderFade() {
    const sec = $('[data-fade=sec]'); if (!sec || !st) return;
    const curve = $('[data-fade=mode]'), next = $('[data-fade=on]');
    if (document.activeElement !== sec) sec.value = String(st.fade || 0);
    if (document.activeElement !== curve) curve.value = st.fadeCurve || 'equal_power';
    next.checked = !!st.fadeNext;
  }
  document.addEventListener('change', (e) => {
    const el = e.target.closest('[data-fade]'); if (!el) return;
    const k = el.dataset.fade;
    cmd('fade', { [k]: k === 'on' ? el.checked : k === 'sec' ? +el.value : el.value });
  });
  document.addEventListener('htmx:afterSettle', renderFade);
  // ---------- the account's YouTube settings ----------
  function renderPrefs() {
    if (!st) return;
    document.documentElement.classList.toggle('no-yt', !!st.noYoutube);
    const src = $('#quick-src'); if (st.noYoutube && src && src.value === 'yt') setQSrc('lib');
    for (const el of $$('[data-pref]')) el.checked = el.dataset.pref === 'youtube' ? !st.noYoutube : !st.noAutoDownload;
  }
  document.addEventListener('change', (e) => {
    const el = e.target.closest('[data-pref]'); if (el) cmd(el.dataset.pref, { on: el.checked });
  });
  document.addEventListener('htmx:afterSettle', renderPrefs);

  // Both elements report; only the one being heard counts.
  const heard = (type, fn) => [audio, spare].forEach((el) => el.addEventListener(type, () => { if (el === audio) fn(); }));
  heard('loadedmetadata', () => { if (pendingSeek != null) seekAudio(pendingSeek); });
  heard('ended', () => { if (st && st.active === devId && st.track && asked !== st.track.id) send({ t: 'ended', song: st.track.id, index: st.index }); });
  heard('error', () => {
    if (!st || st.active !== devId || !srcId) return;
    errStreak++; toast('Could not play this track');
    if (errStreak <= 3 && st.track) setTimeout(() => send({ t: 'ended', song: st.track.id, index: st.index }), 600);
  });
  heard('timeupdate', () => {
    if (!st || st.active !== devId || !st.track || !st.playing) return;
    const n = Date.now(); if (n - lastProgress < 4000) return; lastProgress = n;
    send({ t: 'progress', song: st.track.id, pos: Math.round(audio.currentTime * 1000), ts: serverNow(), seek: seekSeen });
  });
  heard('playing', () => { // started (after loading): correct the server's clock right away
    if (!st || st.active !== devId || !st.track || !st.playing) return;
    lastProgress = Date.now(); send({ t: 'progress', song: st.track.id, pos: Math.round(audio.currentTime * 1000), ts: serverNow(), seek: seekSeen });
  });
  heard('pause', () => {
    if (!st || st.active !== devId || !st.playing || audio.ended || Date.now() < ignorePauseUntil) return;
    cmd('pause'); // paused from outside the page (headset key, OS interruption)
  });

  // ---------- rendering ----------
  function renderPlayer() {
    const t = st.track;
    $('#pl-title').textContent = t ? t.title : 'Nothing playing';
    $('#pl-artist').textContent = t ? t.artist : 'Pick something to play';
    radioButton(t);
    const img = $('#pl-cover'), link = $('#pl-cover-link');
    if (t) { const u = `${B}/rest/getCoverArt?id=tr_${t.id}&size=128`; if (img.dataset.src !== u) { img.dataset.src = u; img.src = u; img.classList.remove('hidden'); } link.href = B + '/album/' + t.albumId; }
    else { img.classList.add('hidden'); img.removeAttribute('src'); delete img.dataset.src; link.href = '#'; }
    const play = $('#pl-play');
    $('[data-i=play]', play).classList.toggle('hidden', st.playing); $('[data-i=pause]', play).classList.toggle('hidden', !st.playing);
    play.setAttribute('aria-label', st.playing ? 'Pause' : 'Play');
    const sh = $('#pl-shuffle'); sh.classList.toggle('on', st.shuffle); sh.setAttribute('aria-pressed', st.shuffle);
    const rp = $('#pl-repeat'); rp.classList.toggle('on', st.repeat !== 'off'); rp.setAttribute('aria-pressed', st.repeat !== 'off'); $('#pl-repeat-one').classList.toggle('hidden', st.repeat !== 'one');
    const en = $('#pl-endless'); en.classList.toggle('on', st.endless); en.setAttribute('aria-pressed', st.endless);
    $('#pl-dur').textContent = fmt(dur());
    renderVolume();
    document.title = t && st.playing ? `▶ ${t.title} · ${t.artist}` : (document.title.replace(/^▶ .* · .*$/, 'BeeSonic') || 'BeeSonic');
    markPlaying(); renderStatus(); updateMediaSession(); renderFull(); renderFade(); renderPrefs(); tick();
  }

  const VOL_HOLD_MS = 1000;
  let volTimer = 0, volSettle = 0, volHold = 0, volDown = false;
  function volumes() { return [$('#pl-vol'), $('#fp-vol')]; }
  function renderVolume() {
    if (!st || volDown || Date.now() < volHold) return;
    for (const el of volumes()) { el.value = st.volume; setFill(el); }
    for (const b of [$('#pl-mute'), $('#fp-mute')]) { b.classList.toggle('opacity-50', st.volume === 0); b.setAttribute('aria-label', st.volume === 0 ? 'Unmute' : 'Mute'); }
  }
  function setFill(el) { const p = (el.value - el.min) / (el.max - el.min) * 100; el.style.setProperty('--p', p + '%'); }

  // shownPos is what the progress bar shows: on the device that plays, the audio's own time (a YouTube song can take
  // seconds to start while the server's clock already runs); elsewhere the server's position.
  function shownPos() {
    // Just after a seek the bar stays where it was dropped until the server's answer has moved the audio.
    if (seekHold && st && st.seek === seekHold.seek && Date.now() < seekHold.until) return seekHold.pos;
    if (st && st.track && st.active === devId && srcId === st.track.id) {
      const d = dur(), p = pendingSeek != null ? pendingSeek * 1000 : audio.currentTime * 1000; return d ? Math.min(p, d) : p;
    }
    return position();
  }

  function tick() {
    if (!st || dragging) return;
    const d = dur(), p = shownPos();
    $('#pl-cur').textContent = fmt(p);
    for (const el of [$('#pl-seek'), $('#pl-seek-m'), $('#fp-seek')]) { el.value = d ? Math.round(p / d * 1000) : 0; setFill(el); }
    $('#fp-cur').textContent = fmt(p);
  }
  setInterval(tick, 250);

  function markPlaying() {
    const id = st && st.track ? String(st.track.id) : '';
    for (const el of $$('[data-song-id].is-playing')) el.classList.remove('is-playing');
    if (id) for (const el of $$(`#main [data-song-id="${id}"]`)) el.classList.add('is-playing');
    document.body.classList.toggle('is-playing', !!(st && st.playing));
  }

  function renderStatus() {
    const el = $('#pl-status'); if (!el) return;
    let txt = '';
    if (!connected) txt = 'Reconnecting…';
    else if (st && st.active && st.active !== devId) { const d = devices.find((x) => x.id === st.active); txt = d ? 'Playing on ' + d.name : ''; }
    el.textContent = txt; el.classList.toggle('hidden', !txt);
    const away = !!(st && st.active && st.active !== devId), on = away && devices.find((x) => x.id === st.active);
    $('#pl-devices-btn').classList.toggle('on', away);
    const label = !connected ? 'Reconnecting…' : on ? on.name : away ? 'Another device' : 'This device';
    $('#fp-device').textContent = label; $('#fp-devices-btn').classList.toggle('text-violet-300', away);
    $('#fp-devices-btn').setAttribute('aria-label', 'Playing on: ' + label + '. Choose a device');
  }

  // Settings → Devices and speakers: every device of the list, hidden ones too, with a choice to show or hide it and, for
  // a TV, its own settings page (a plain-HTTP page on the home network, so a tab of its own: an HTTPS page cannot frame
  // it). An admin can also hide a speaker for everyone; those are in no device list, so they come with the page.
  function renderSettingsDevices() {
    const ul = $('#set-devices'); if (!ul) return;
    if (ul.contains(document.activeElement) && document.activeElement.tagName === 'SELECT') return; // a menu may be open; its change draws again
    const speakers = JSON.parse(ul.dataset.speakers || 'null') || [], gone = speakers.filter((s) => s.Hidden);
    const rows = devices.filter((d) => d.id !== devId && !gone.some((s) => s.ID === d.id))
      .concat(gone.map((s) => ({ id: s.ID, name: s.Name || s.ID, type: 'speaker', everyone: true, away: !s.Found })));
    ul.replaceChildren();
    if (!rows.length) { const li = document.createElement('li'); li.className = 'py-2 text-sm text-zinc-500'; li.textContent = 'No other devices are on just now.'; ul.appendChild(li); return; }
    for (const d of rows) {
      const li = document.createElement('li'); li.className = 'flex items-center gap-3 py-2.5';
      const phone = d.type === 'phone' || d.type === 'android', kind = d.type === 'tv' ? 'TV' : d.type === 'speaker' ? 'Speaker' : phone ? 'Phone' : 'Browser';
      li.innerHTML = `<svg class="i size-5 shrink-0 text-zinc-400" aria-hidden="true"><use href="#i-${phone ? 'phone' : d.type === 'speaker' ? 'volume' : 'devices'}"/></svg><span class="min-w-0 flex-1"><span class="block truncate text-sm"></span><span class="block text-xs text-zinc-500"></span></span>`;
      li.classList.toggle('opacity-60', !!(d.hidden || d.everyone));
      $('span span', li).textContent = d.name;
      $('span span + span', li).textContent = kind + (d.away ? ' · not found just now' : '');
      if (d.web) {
        const g = document.createElement('a'); g.href = d.web; g.target = '_blank'; g.rel = 'noopener';
        g.className = 'rounded-md p-2 text-zinc-400 hover:bg-white/5 hover:text-zinc-100'; g.title = `${d.name} settings`; g.setAttribute('aria-label', g.title);
        g.innerHTML = '<svg class="i size-4" aria-hidden="true"><use href="#i-settings"/></svg>';
        li.appendChild(g);
      }
      const pick = document.createElement('select'); pick.className = 'field !py-1.5 text-xs'; pick.setAttribute('aria-label', `Show ${d.name}`);
      const choices = [['show', 'Shown'], ['me', 'Hidden for me']];
      if (d.everyone || speakers.some((s) => s.ID === d.id)) choices.push(['all', 'Hidden for everyone']);
      for (const [v, text] of choices) pick.add(new Option(text, v));
      const was = pick.value = d.everyone ? 'all' : d.hidden ? 'me' : 'show';
      pick.onchange = async () => {
        const now = pick.value; pick.blur();
        if ((now === 'all') !== (was === 'all')) {
          const r = await fetch(`${B}/ui/speakers/${encodeURIComponent(d.id)}`, { method: 'POST', headers: { 'HX-Request': 'true' }, body: new URLSearchParams({ hide: now === 'all' ? '1' : '0' }) }).catch(() => null);
          if (!r || !r.ok) { toast('Could not change it'); renderSettingsDevices(); return; }
          for (const s of speakers) if (s.ID === d.id) s.Hidden = now === 'all';
          ul.dataset.speakers = JSON.stringify(speakers);
        }
        // What this account chose before stays under "for everyone", so it is always said again.
        if (now !== 'all') cmd('hidedevice', { device: d.id, on: now === 'me' });
        renderSettingsDevices();
      };
      li.appendChild(pick); ul.appendChild(li);
    }
  }
  function settingsShown() { renderSettingsDevices(); const a = $('[data-server-address]'); if (a) a.textContent = location.origin + B; }
  document.body.addEventListener('htmx:afterSettle', settingsShown); settingsShown();

  function renderDevices() {
    renderSettingsDevices();
    for (const box of $$('[data-devices]')) fillDevices(box);
  }
  function fillDevices(box) {
    box.replaceChildren();
    const h = document.createElement('div'); h.className = 'px-3 pb-1 pt-2 text-xs font-medium uppercase tracking-wider text-zinc-500'; h.textContent = 'Play on'; box.appendChild(h);
    for (const d of devices) {
      if (d.hidden && !(st && st.active === d.id)) continue; // hidden in Settings → Devices, unless it plays now
      const b = document.createElement('button'); b.type = 'button'; b.setAttribute('role', 'menuitem');
      const active = st && st.active === d.id;
      b.className = 'flex w-full items-center gap-3 rounded-lg px-3 py-2 text-left text-sm transition-colors hover:bg-white/5 ' + (active ? 'text-violet-300' : 'text-zinc-200');
      b.innerHTML = `<svg class="i size-5 shrink-0" aria-hidden="true"><use href="#i-${d.type === 'phone' ? 'phone' : 'devices'}"/></svg><span class="min-w-0 flex-1"><span class="block truncate"></span><span class="block text-xs text-zinc-500"></span></span>`;
      $('span span', b).textContent = d.name + (d.id === devId ? ' (this device)' : '');
      b.disabled = !!d.unavailable;
      $('span span + span', b).textContent = d.unavailable ? 'Unavailable' : active ? (st.playing ? 'Playing' : 'Active') : d.shared ? (d.type === 'speaker' ? `${d.host} is listening · ask` : 'Shared TV') : 'Available';
      b.onclick = () => { cmd('transfer', { device: d.id, play: !!(st && st.playing) }); closeDevices(); };
      box.appendChild(b);
    }
  }

  function renderScan(s) {
    for (const el of $$('[data-scan]')) {
      const pct = s.total ? Math.min(100, Math.floor(s.done * 100 / s.total)) : 0;
      $('[data-role=phase]', el).textContent = s.scanning ? (s.phase === 'discovering' ? 'Discovering files…' : s.phase === 'finalizing' ? 'Finishing up…' : 'Indexing library…') : 'Library';
      const pe = $('[data-role=pct]', el); pe.textContent = s.total ? pct + '%' : ''; pe.classList.toggle('hidden', !s.scanning);
      const tr = $('[data-role=track]', el); tr.classList.toggle('hidden', !s.scanning); tr.setAttribute('aria-valuenow', pct);
      $('[data-role=bar]', el).style.width = pct + '%';
      $('[data-role=detail]', el).textContent = s.scanning
        ? `${s.done.toLocaleString()} / ${s.total.toLocaleString()} files${s.added ? ` · ${s.added.toLocaleString()} new` : ''}`
        : `${(s.songs || 0).toLocaleString()} songs · ${(s.albums || 0).toLocaleString()} albums`;
    }
    if (wasScanning && !s.scanning) {
      const ch = s.added + s.updated + s.removed;
      toast(ch ? `Library updated: ${s.added} added, ${s.updated} changed, ${s.removed} removed` : 'Library is up to date');
      if (ch && $('#main [data-tracklist], #main .grid')) refreshMainSoft();
    }
    wasScanning = s.scanning;
  }
  let wasScanning = false;
  function refreshMainSoft() { const m = $('#main'); if (m && m.scrollTop < 40 && !path().startsWith('/settings')) htmx.ajax('GET', location.pathname + location.search, { target: '#main', swap: 'innerHTML' }); }

  // ---------- queue drawer ----------
  const qp = $('#queue-panel');
  const queueOpen = () => qp && !qp.classList.contains('hidden');
  function refreshQueue() { if (queueOpen() || fullOpen()) htmx.trigger(document.body, 'queue-refresh'); }
  function toggleQueue(force) {
    const open = force != null ? force : !queueOpen();
    qp.classList.toggle('hidden', !open); qp.classList.toggle('flex', open);
    for (const b of [$('#pl-queue-btn')]) b.setAttribute('aria-expanded', open);
    if (open) htmx.trigger(document.body, 'queue-refresh');
  }


  // ---------- for the visualizer ----------
  // viz.js draws from the sound of these elements. It only reads.
  window.BeeSonic = Object.freeze({
    /** Both audio elements: they take turns at each crossfade. */
    get audio() { return [audio, spare]; },
    /** This device is the one playing, and its song. */
    get here() { return !!st && st.active === devId && !!st.track; },
    get playing() { return !!st && st.playing; },
    get song() { const t = st && st.track; return t ? { id: t.id, title: t.title, artist: t.artist, album: t.album, seconds: t.dur || 0 } : null; },
    get position() { return shownPos(); },
  });

  // ---------- maximised player ----------
  const fp = $('#fullplayer');
  const fullOpen = () => fp && !fp.classList.contains('hidden');
  const liked = new Map(); // song id -> starred, overrides the (possibly stale) value in the state
  function toggleFull(force) {
    const open = force != null ? force : !fullOpen();
    fp.classList.toggle('hidden', !open); fp.classList.toggle('flex', open);
    document.body.classList.toggle('overflow-hidden', open);
    if (open) { renderFull(); htmx.trigger(document.body, 'queue-refresh'); $('#fp-close').focus({ preventScroll: true }); }
  }
  function setQ(on) { fp.dataset.q = on ? '1' : '0'; $('#fp-queue-toggle').setAttribute('aria-pressed', on); if (on) scrollQueue(); }
  function scrollQueue() { const box = $('#fp-queue-body'), cur = $('li[data-current]', box); if (cur) { cur.style.position = 'static'; const down = cur.getBoundingClientRect().top - box.getBoundingClientRect().top; cur.style.position = ''; box.scrollTop += down - 8; } fp.scrollTop = 0; }
  document.body.addEventListener('htmx:afterSwap', (e) => { if (e.target && e.target.id === 'fp-queue-body') scrollQueue(); });
  // two stacked blurred backgrounds that cross-fade, so a track change never flashes
  let bgFlip = false;
  function setFpBg(url) {
    const a = $('#fp-bg'), b = $('#fp-bg2'); if (!a || !b) return;
    const show = bgFlip ? a : b, hide = bgFlip ? b : a; bgFlip = !bgFlip;
    show.onload = () => { show.classList.replace('opacity-0', 'opacity-50'); hide.classList.replace('opacity-50', 'opacity-0'); };
    show.onerror = () => { for (const x of [show, hide]) x.classList.replace('opacity-50', 'opacity-0'); }; // no cover: not the last song's colours
    show.src = url;
  }
  function renderFull() {
    if (!fp || !st || !fullOpen()) return;
    const t = st.track;
    $('#fp-title').textContent = t ? t.title : 'Nothing playing';
    $('#fp-title').href = t ? B + '/album/' + t.albumId : '#';
    $('#fp-artist').textContent = t ? t.artist : '';
    $('#fp-from').textContent = (st && st.src) || (t && t.album) || 'BeeSonic';
    const img = $('#fp-cover');
    if (t) {
      const u = `${B}/rest/getCoverArt?id=tr_${t.id}&size=720`;
      if (img.dataset.src !== u) { img.dataset.src = u; img.src = u; img.classList.remove('hidden'); setFpBg(`${B}/rest/getCoverArt?id=tr_${t.id}&size=96`); }
    } else { img.classList.add('hidden'); img.removeAttribute('src'); delete img.dataset.src; }
    const play = $('#fp-play');
    $('[data-i=play]', play).classList.toggle('hidden', st.playing); $('[data-i=pause]', play).classList.toggle('hidden', !st.playing);
    play.setAttribute('aria-label', st.playing ? 'Pause' : 'Play');
    const sh = $('#fp-shuffle'); sh.classList.toggle('on', st.shuffle); sh.setAttribute('aria-pressed', st.shuffle);
    const rp = $('#fp-repeat'); rp.classList.toggle('on', st.repeat !== 'off'); rp.setAttribute('aria-pressed', st.repeat !== 'off'); $('#fp-repeat-one').classList.toggle('hidden', st.repeat !== 'one');
    const en = $('#fp-endless'); en.classList.toggle('on', st.endless); en.setAttribute('aria-pressed', st.endless);
    $('#fp-dur').textContent = fmt(dur());
    const on = t ? (liked.has(t.id) ? liked.get(t.id) : !!t.starred) : false;
    $('#fp-heart').classList.toggle('on', on); $('#fp-heart').setAttribute('aria-pressed', on);
  }
  $('#fp-close').onclick = () => toggleFull(false);
  $('#fp-queue-toggle').onclick = () => setQ(fp.dataset.q !== '1');
  $('#fp-play').onclick = () => $('#pl-play').click();
  $('#fp-prev').onclick = () => cmd('prev');
  $('#fp-next').onclick = () => cmd('next');
  $('#fp-shuffle').onclick = () => $('#pl-shuffle').click();
  $('#fp-repeat').onclick = () => $('#pl-repeat').click();
  $('#fp-endless').onclick = () => $('#pl-endless').click();
  $('#fp-title').addEventListener('click', () => toggleFull(false));
  $('#fp-heart').onclick = async () => {
    const t = st && st.track; if (!t) return;
    const on = !(liked.has(t.id) ? liked.get(t.id) : !!t.starred);
    liked.set(t.id, on); renderFull();
    try { await fetch(B + '/ui/star', { method: 'POST', credentials: 'same-origin', headers: { 'HX-Request': 'true', 'Content-Type': 'application/x-www-form-urlencoded' }, body: `kind=song&id=${t.id}&on=${on ? 1 : 0}` }); }
    catch { liked.set(t.id, !on); renderFull(); toast('Could not update'); }
  };
  { const el = $('#fp-seek');
    el.addEventListener('input', () => { dragging = true; setFill(el); $('#fp-cur').textContent = fmt(el.value / 1000 * dur()); });
    el.addEventListener('change', () => { dragging = false; const d = dur(); if (d) seekTo(Math.round(el.value / 1000 * d)); }); }
  // click anywhere on the bottom player bar (but not on its controls) to maximise
  $('#player').addEventListener('click', (e) => {
    if (e.target.closest('button, input, #pl-devices, #pl-status')) return;
    e.preventDefault(); e.stopPropagation(); if (st && st.track) toggleFull(true);
  }, true);

  // ---------- media session ----------
  function updateMediaSession() {
    if (!('mediaSession' in navigator) || !st || !st.track) return;
    const t = st.track;
    if (updateMediaSession.id !== t.id) {
      updateMediaSession.id = t.id;
      navigator.mediaSession.metadata = new MediaMetadata({ title: t.title, artist: t.artist, album: t.album, artwork: [{ src: `${B}/rest/getCoverArt?id=tr_${t.id}&size=512`, sizes: '512x512', type: 'image/jpeg' }] });
    }
    navigator.mediaSession.playbackState = st.playing ? 'playing' : 'paused';
  }
  if ('mediaSession' in navigator) {
    const h = (a, f) => { try { navigator.mediaSession.setActionHandler(a, f); } catch { /* unsupported */ } };
    h('play', () => cmd('play')); h('pause', () => cmd('pause')); h('previoustrack', () => cmd('prev')); h('nexttrack', () => cmd('next'));
    h('seekto', (d) => seekTo(Math.round(d.seekTime * 1000)));
  }

  // ---------- controls ----------
  $('#pl-play').onclick = () => {
    if (st && st.active === devId && st.playing && blocked) { audio.play().then(() => { blocked = false; }).catch(() => {}); return; }
    cmd('toggle');
  };
  $('#pl-prev').onclick = () => cmd('prev');
  $('#pl-next').onclick = () => cmd('next');
  $('#pl-shuffle').onclick = () => cmd('shuffle', { on: !(st && st.shuffle) });
  $('#pl-repeat').onclick = () => cmd('repeat', { mode: { off: 'all', all: 'one', one: 'off' }[st ? st.repeat : 'off'] });
  $('#pl-endless').onclick = () => cmd('endless', { on: !(st && st.endless) });
  for (const el of [$('#pl-seek'), $('#pl-seek-m')]) {
    el.addEventListener('input', () => { dragging = true; setFill(el); const d = dur(); $('#pl-cur').textContent = fmt(el.value / 1000 * d); });
    el.addEventListener('change', () => { dragging = false; const d = dur(); if (d) seekTo(Math.round(el.value / 1000 * d)); });
  }
  // The volume sliders follow the session, whoever changes it, except while this one is being moved here: the answers
  // to its own earlier steps would pull it back. (Having the focus is not enough: it stays after a click.)
  for (const el of volumes()) {
    el.addEventListener('pointerdown', () => { volDown = true; });
    el.addEventListener('input', () => {
      const v = +el.value; if (st && st.active === devId && !fadeTimer) audio.volume = v / 100;
      for (const other of volumes()) { other.value = v; setFill(other); }
      volHold = Date.now() + VOL_HOLD_MS;
      clearTimeout(volTimer); volTimer = setTimeout(() => cmd('volume', { vol: v }), 80);
      clearTimeout(volSettle); volSettle = setTimeout(renderVolume, VOL_HOLD_MS + 20);
    });
  }
  for (const end of ['pointerup', 'pointercancel']) window.addEventListener(end, () => { if (volDown) { volDown = false; renderVolume(); } });
  let lastVol = 60;
  $('#fp-mute').onclick = $('#pl-mute').onclick = () => { const v = st ? st.volume : 80; if (v > 0) { lastVol = v; cmd('volume', { vol: 0 }); } else cmd('volume', { vol: lastVol }); };
  const devBtn = $('#pl-devices-btn');
  const openDevices = () => $$('[data-devices]').filter((box) => !box.classList.contains('hidden'));
  function closeDevices() {
    for (const box of openDevices()) box.classList.add('hidden');
    for (const b of [devBtn, $('#fp-devices-btn')]) b.setAttribute('aria-expanded', 'false');
  }
  for (const [b, box] of [[devBtn, $('#pl-devices')], [$('#fp-devices-btn'), $('#fp-devices')]]) b.onclick = (e) => {
    e.stopPropagation(); const open = box.classList.contains('hidden'); closeDevices();
    if (open) { fillDevices(box); box.classList.remove('hidden'); b.setAttribute('aria-expanded', 'true'); }
  };
  $('#pl-devices-btn-m').onclick = (e) => { e.stopPropagation(); const box = $('#pl-devices'); box.classList.toggle('hidden'); box.classList.add('!fixed', 'bottom-36', 'right-3'); };
  $('#pl-queue-btn').onclick = () => toggleQueue();
  $('#pl-queue-btn-m').onclick = () => toggleQueue();
  document.addEventListener('click', (e) => { if (openDevices().some((box) => !box.contains(e.target))) closeDevices(); });

  document.addEventListener('keydown', (e) => {
    if (e.target.closest('input, textarea, select, [contenteditable]') || e.metaKey || e.ctrlKey || e.altKey) return;
    if (e.code === 'Space') { e.preventDefault(); cmd('toggle'); }
    // In the full player the arrows alone do it too.
    else if ((e.shiftKey || (fullOpen() && !document.querySelector('dialog[open]'))) && /^Arrow(Right|Left)$/.test(e.key)) { e.preventDefault(); if (!e.repeat) cmd(e.key === 'ArrowRight' ? 'next' : 'prev'); }
    else if (e.key === 'Escape') { if (openDevices().length) { closeDevices(); return; } if (fullOpen()) { toggleFull(false); return; } toggleQueue(false); }
  });

  // ---------- delegated actions from server-rendered markup ----------
  const sampleWindow = (ids, idx) => { if (ids.length <= 500) return [ids, idx]; const s = Math.max(0, Math.min(idx - 100, ids.length - 500)); return [ids.slice(s, s + 500), idx - s]; };
  // "Download" / "Download and play next" on a YouTube search result: the server starts the job and returns the
  // song id, which can be queued at once (it streams while it downloads).
  // next: download and play next; queue: download and add to the end of the queue; neither: only download.
  async function ytDownload(id, qs, next, queue) {
    try {
      const j = await rest('ytDownload', Object.assign(Object.fromEntries(new URLSearchParams(qs || '')), { id }));
      if (next) { cmd('add_queue', { ids: [j.song], next: true }); toast(j.inLibrary ? 'Already in library · playing next' : 'Downloading · playing next'); }
      else if (queue) { cmd('add_queue', { ids: [j.song], next: false }); toast(j.inLibrary ? 'Added to queue' : 'Downloading · added to queue'); }
      else toast(j.inLibrary ? 'Already in your library' : 'Downloading…');
    } catch (e) { toast(e.message || 'Download failed'); }
  }
  // Only a playlist replaces the queue: anything else is put after the playing song and played.
  const playNow = (ids) => cmd('play_one', { ids: ids.slice(0, 500) });
  const mixed = (ids) => ids.map((id) => [Math.random(), id]).sort((a, b) => a[0] - b[0]).map((x) => x[1]);
  // mode: '' plays now; 'next' puts the songs after the current one; 'queue' adds them at the end.
  async function playRef(ref, shuffle, qs, mode) {
    try {
      const r = await fetch(B + '/ui/ids?ref=' + encodeURIComponent(ref) + (qs ? '&' + qs : ''), { credentials: 'same-origin' }); const j = await r.json();
      if (!j.ids || !j.ids.length) { toast('Nothing to play'); return; }
      if (mode === 'next' || mode === 'queue') {
        const n = j.ids.length, what = n === 1 ? '' : ` ${n} songs`;
        cmd('add_queue', { ids: j.ids, next: mode === 'next' });
        toast(mode === 'next' ? `Playing next${what ? ':' + what : ''}` : `Added${what} to queue`); return;
      }
      let idx = 0;
      if (shuffle && /^(playlist|ytpl):/.test(ref)) { if (!st || !st.shuffle) cmd('shuffle', { on: true }); idx = Math.floor(Math.random() * j.ids.length); }
      if (!/^(playlist|ytpl):/.test(ref)) { playNow(shuffle ? mixed(j.ids) : j.ids); return; }
      if (j.index) idx = j.index; const [ids, i] = sampleWindow(j.ids, idx); cmd('set_queue', { ids, index: i, play: true, src: j.name || '', ref: /^playlist:/.test(ref) ? ref : '' });
    } catch { toast('Could not load tracks'); }
  }
  document.addEventListener('click', (e) => {
    const b = e.target.closest('[data-action]'); if (!b) return;
    switch (b.dataset.action) {
      case 'play-row': {
        const row = b.closest('[data-song-id]'), list = row.closest('[data-tracklist]');
        const rows = $$('[data-song-id]', list).filter((r) => r.closest('[data-tracklist]') === list);
        const [ids, i] = sampleWindow(rows.map((r) => +r.dataset.songId), rows.indexOf(row));
        if (st && st.track && st.track.id === +row.dataset.songId && st.queue.length) { cmd('toggle'); break; }
        if (list.hasAttribute('data-playlist')) cmd('set_queue', { ids, index: i, play: true, src: list.dataset.from || '' });
        else playNow([+row.dataset.songId]);
        break;
      }
      case 'play-all': { const list = $('[data-tracklist]'); const ids = $$('[data-song-id]', list).map((r) => +r.dataset.songId); if (ids.length) playNow(ids); break; }
      case 'quick-open': openQuick(); break;
      case 'play-ref': playRef(b.dataset.ref, !!b.dataset.shuffle, b.dataset.qs, b.dataset.mode); break;
      case 'yt-dl': ytDownload(b.dataset.ytid, b.dataset.qs, !!b.dataset.next, !!b.dataset.queue); break;
      case 'pl-add': htmx.ajax('GET', `/ui/playlist-menu?songs=${b.dataset.id}`, { target: '#plmenu', swap: 'innerHTML' }); break;
      case 'song-dl': { const a = document.createElement('a'); a.href = `${B}/rest/download?id=${b.dataset.id}`; a.download = ''; document.body.appendChild(a); a.click(); a.remove(); break; }
      case 'dl-ctl': rest('ytDownloadCtl', b.dataset.all ? { action: b.dataset.act, all: '1' } : { action: b.dataset.act, id: b.dataset.id }).catch((e) => toast(e.message)); break;
      case 'yt-dl-pl': rest('ytAddPlaylist', { id: b.dataset.ytid }).then((p) => toast(p.state === 'done' ? 'Playlist already added' : `Downloading playlist · ${p.total} songs`), (e) => toast(e.message)); break;
      case 'radio-add': {
        e.preventDefault(); e.stopPropagation();
        if (b.disabled) break; b.disabled = true; b.classList.add('animate-pulse');
        rest('radioAddStation', { id: b.dataset.sid }).then(() => {
          const ok = document.createElement('span'); ok.className = 'grid size-8 shrink-0 place-items-center rounded-full text-emerald-400'; ok.title = 'Saved';
          ok.innerHTML = '<svg class="i size-4" aria-hidden="true"><use href="#i-check"/></svg>';
          b.replaceWith(ok); toast('Added ' + (b.dataset.name || 'radio'));
        }).catch((err) => { b.disabled = false; b.classList.remove('animate-pulse'); toast(err.message || 'Could not add the radio'); });
        break;
      }
      case 'radio-edit': e.preventDefault(); e.stopPropagation(); radioEdit(+b.dataset.rid.replace('saved-', '')); break;
      case 'queue-add': cmd('add_queue', { ids: b.dataset.ids.split(',').map(Number), next: e.shiftKey }); toast(e.shiftKey ? 'Playing next' : 'Added to queue'); break;
      case 'queue-play': cmd('play_index', { index: +b.dataset.idx }); break;
      case 'queue-remove': cmd('remove', { index: +b.dataset.idx }); toast('Removed from queue'); break;
      case 'queue-next': queueNext(+b.dataset.idx); break;
      case 'queue-clear': cmd('clear'); break;
      case 'queue-close': toggleQueue(false); break;
      case 'qrecent': qin.value = b.dataset.text; send({ t: 'cmd', c: 'search', q: b.dataset.text }); qin.focus(); if (window.htmx) htmx.trigger(qin, 'search'); break;
      case 'qrecent-del': { e.stopPropagation(); send({ t: 'cmd', c: 'searchDel', q: b.dataset.text }); const row = b.closest('.qgroup'); if (row) row.remove(); qin.focus(); break; }
      case 'qrecent-clear': send({ t: 'cmd', c: 'searchClear' }); qin.focus(); break;
    }
  });
  // ---------- quick search (Ctrl/Cmd+K or "/") ----------
  const quick = $('#quick'), qin = $('#quick-input');
  function openQuick() {
    if (!quick) return; if (!quick.open) quick.showModal(); qin.focus(); qin.select();
    // Nothing typed: the recent searches.
    if (!qin.value.trim() && window.htmx) htmx.trigger(qin, 'search');
  }
  // The account's recent searches changed (here or on another device): refresh them if they are on screen.
  function searchesChanged() { if (quick && quick.open && !qin.value.trim() && window.htmx) htmx.trigger(qin, 'search'); }
  // Using a result keeps what was typed in the recent searches, for every device of the account.
  if (quick) quick.addEventListener('click', (e) => {
    const t = e.target.closest('#quick-results a, #quick-results button'); if (!t || /^qrecent/.test(t.dataset.action || '') || t.dataset.qsrc) return;
    const q = qin.value.trim(); if (q.length >= 2) send({ t: 'cmd', c: 'search', q });
  }, true);
  // What kind of result to show: everything, or one kind only (YouTube has songs and playlists, radio no kinds).
  function setQKind(v, quiet) {
    const h = $('#quick-kind'); if (!h) return; h.value = v;
    $$('[data-qkind]').forEach((b) => b.setAttribute('aria-pressed', b.dataset.qkind === v ? 'true' : 'false'));
    if (!quiet) { qin.focus(); if (window.htmx) htmx.trigger(qin, 'search'); }
  }
  document.addEventListener('click', (e) => { const b = e.target.closest('[data-qkind]'); if (b) setQKind(b.dataset.qkind); });
  // Home playlists: favorites, newest added or last played.
  function showPlaylists(sec, k) {
    $$('[data-plsort]', sec).forEach((x) => x.setAttribute('aria-pressed', x.dataset.plsort === k ? 'true' : 'false'));
    $$('[data-pllist]', sec).forEach((l) => { l.hidden = l.dataset.pllist !== k; });
  }
  document.addEventListener('click', (e) => {
    const b = e.target.closest('[data-plsort]'), sec = b && b.closest('[data-plsec]');
    if (sec) showPlaylists(sec, b.dataset.plsort);
  });
  // A playlist starred or unstarred on Home: Home again, so Favorites has it, still showing the same list.
  document.addEventListener('htmx:afterRequest', (e) => {
    const b = e.detail.elt, sec = b && b.dataset && b.dataset.starKind === 'playlist' && b.closest('[data-plsec]');
    if (!sec || !e.detail.successful) return;
    const on = $('[data-plsort][aria-pressed=true]', sec), k = on ? on.dataset.plsort : '';
    htmx.ajax('GET', location.pathname + location.search, { target: '#main', swap: 'innerHTML' }).then(() => {
      const again = $('#main [data-plsec]'); if (again && k) showPlaylists(again, k);
    });
  });
  // Home filter pills: show only the chosen source (click again to show everything)
  document.addEventListener('click', (e) => {
    const b = e.target.closest('[data-hsrc]'); if (!b) return;
    const on = b.getAttribute('aria-pressed') !== 'true';
    $$('[data-hsrc]').forEach((x) => x.setAttribute('aria-pressed', 'false'));
    if (on) b.setAttribute('aria-pressed', 'true');
    $$('[data-hsec]').forEach((sec) => { sec.hidden = on && sec.dataset.hsec !== b.dataset.hsrc; });
  });
  function setQSrc(v) {
    const h = $('#quick-src'); if (!h) return; h.value = v;
    const kinds = $('#quick-kinds'); if (kinds) kinds.hidden = v === 'radio';
    $$('[data-qkind-lib]').forEach((b) => { b.hidden = v === 'yt'; });
    const k = $('#quick-kind'); if (k && v === 'yt' && (k.value === 'albums' || k.value === 'artists')) setQKind('all', true);
    $$('[data-qsrc]').forEach((b) => b.setAttribute('aria-pressed', b.dataset.qsrc === v ? 'true' : 'false'));
    qin.placeholder = v === 'yt' ? 'Search YouTube songs and playlists…' : v === 'radio' ? 'Search internet radio stations…' : 'Search songs, albums, artists…';
    qin.focus(); if (window.htmx) htmx.trigger(qin, 'search');
  }
  document.addEventListener('click', (e) => { const b = e.target.closest('[data-qsrc]'); if (b) setQSrc(b.dataset.qsrc); });
  const qitems = () => $$('#quick-results [data-q]');
  document.addEventListener('keydown', (e) => {
    const ae = document.activeElement;
    const typing = !!ae && (/^(INPUT|TEXTAREA|SELECT)$/.test(ae.tagName) || ae.isContentEditable);
    if ((e.key === 'k' || e.key === 'K') && (e.metaKey || e.ctrlKey)) { e.preventDefault(); if (quick && quick.open) quick.close(); else openQuick(); return; }
    if (e.key === '/' && !typing && !e.metaKey && !e.ctrlKey && !e.altKey) { e.preventDefault(); openQuick(); return; }
    if (!quick || !quick.open) return;
    const items = qitems(), i = items.indexOf(ae);
    if (e.key === 'ArrowDown') { e.preventDefault(); (items[i + 1] || items[0] || qin).focus(); }
    else if (e.key === 'ArrowUp') { e.preventDefault(); if (i <= 0) qin.focus(); else items[i - 1].focus(); }
    else if (e.key === 'Enter' && ae === qin && items[0]) { e.preventDefault(); items[0].click(); }
  });
  if (quick) quick.addEventListener('click', (e) => { if (e.target === quick) quick.close(); else if (e.target.closest('[data-q-close]')) setTimeout(() => quick.close(), 0); });
  // click anywhere on a song row (outside links and buttons) to play it
  let qDragged = 0; // time of the last queue drag, so the click that ends it does not also play the row
  document.addEventListener('click', (e) => {
    if (e.target.closest('a,button,input,select,textarea') || Date.now() - qDragged < 300) return;
    const row = e.target.closest('[data-rowplay], #main [data-song-id]'); if (!row) return;
    const b = $('[data-action=play-row],[data-action=queue-play],[data-action=play-ref]', row); if (b) b.click();
  });
  // drag the grip of a queue row to reorder the queue (mouse and touch)
  document.addEventListener('pointerdown', (e) => {
    const h = e.target.closest('[data-qdrag]'); if (!h || e.button > 0) return;
    const li = h.closest('li[data-qidx]'), list = li && li.parentElement; if (!list) return;
    e.preventDefault(); // no pointer capture: moving the row in the list would drop it; listen on the window instead
    const from = +li.dataset.qidx;
    const rows = () => $$('li[data-qidx]', list);
    const slots = rows().map((x) => +x.dataset.qidx).sort((x, y) => x - y); // the queue positions shown, in order
    let sc = list.parentElement; while (sc && sc !== document.body && sc.scrollHeight <= sc.clientHeight) sc = sc.parentElement;
    const lift = ['bg-zinc-800', 'shadow-xl', 'shadow-black/60', 'ring-1', 'ring-violet-400/70', 'scale-[1.02]'];
    li.classList.add(...lift); li.style.position = 'relative'; li.style.zIndex = '20';
    let moved = false, auto = 0, lastY = e.clientY;
    const place = (y) => {
      const el = document.elementFromPoint(e.clientX, y), t = el && el.closest('li[data-qidx]');
      if (!t || t === li || t.parentElement !== list) return;
      const r = t.getBoundingClientRect(), ref = y < r.top + r.height / 2 ? t : t.nextElementSibling;
      if (ref === li || ref === li.nextElementSibling) return;
      // slide the other rows into their new places (FLIP) instead of letting them jump
      const others = rows().filter((x) => x !== li), before = new Map(others.map((x) => [x, x.getBoundingClientRect().top]));
      list.insertBefore(li, ref); moved = true;
      for (const x of others) {
        const dy = before.get(x) - x.getBoundingClientRect().top; if (!dy) continue;
        x.animate([{ transform: `translateY(${dy}px)` }, { transform: 'none' }], { duration: 160, easing: 'ease-out' });
      }
    };
    const tick = () => { // scroll the queue while dragging near its top or bottom edge
      if (!sc) return; const r = sc.getBoundingClientRect(), d = lastY < r.top + 40 ? -12 : lastY > r.bottom - 40 ? 12 : 0;
      if (d) { sc.scrollTop += d; place(lastY); } auto = requestAnimationFrame(tick);
    };
    auto = requestAnimationFrame(tick);
    const move = (ev) => { if (ev.pointerId !== e.pointerId) return; ev.preventDefault(); lastY = ev.clientY; place(ev.clientY); };
    const up = (ev) => {
      if (ev.pointerId !== e.pointerId) return;
      cancelAnimationFrame(auto);
      window.removeEventListener('pointermove', move); window.removeEventListener('pointerup', up); window.removeEventListener('pointercancel', up);
      li.classList.remove(...lift); li.style.position = li.style.zIndex = '';
      if (!moved) return;
      qDragged = Date.now();
      const to = slots[rows().indexOf(li)];
      if (to !== undefined && to !== from) cmd('move', { from, to });
    };
    window.addEventListener('pointermove', move); window.addEventListener('pointerup', up); window.addEventListener('pointercancel', up);
  });

  // ---------- confirm dialog (replaces the browser's confirm()) ----------
  const cdlg = $('#confirmdlg');
  function confirmDialog({ title = 'Are you sure?', text = '', ok = 'Delete', danger = true } = {}) {
    return new Promise((resolve) => {
      $('#cd-title').textContent = title; $('#cd-text').textContent = text;
      const b = $('#cd-ok'); b.textContent = ok;
      b.className = 'rounded-lg px-4 py-2 text-sm font-medium text-white transition-colors focus-visible:outline-2 focus-visible:outline-offset-2 ' + (danger ? 'bg-rose-500 hover:bg-rose-400 focus-visible:outline-rose-300' : 'bg-violet-500 hover:bg-violet-400 focus-visible:outline-violet-300');
      cdlg.returnValue = 'cancel';
      cdlg.addEventListener('close', () => resolve(cdlg.returnValue === 'ok'), { once: true });
      cdlg.showModal();
    });
  }
  if (cdlg) {
    cdlg.addEventListener('click', (e) => { if (e.target === cdlg) cdlg.close('cancel'); });
    // every hx-confirm in the app goes through the same dialog
    document.body.addEventListener('htmx:confirm', (e) => {
      if (!e.detail.question) return;
      e.preventDefault();
      confirmDialog({ title: 'Please confirm', text: e.detail.question, ok: 'Continue', danger: /delete|remove|clear/i.test(e.detail.question) }).then((yes) => { if (yes) e.detail.issueRequest(true); });
    });
  }

  // ---------- the Download menu of a YouTube playlist ----------
  function closeYtMenu() {
    const m = $('[data-ytmenu]'); if (!m) return;
    m.classList.add('hidden'); m.previousElementSibling.setAttribute('aria-expanded', 'false');
  }
  document.addEventListener('click', (e) => {
    const b = e.target.closest('[data-action=yt-menu]');
    if (!b) { closeYtMenu(); return; }
    const m = b.nextElementSibling; b.setAttribute('aria-expanded', !m.classList.toggle('hidden'));
  });
  document.addEventListener('keydown', (e) => { if (e.key === 'Escape') closeYtMenu(); });

  // ---------- song menu ----------
  const smenu = $('#songmenu'); let smId = 0, smRow = null, smBtn = null;
  // A queue entry to play next is moved right after the playing song, not copied (as on the phone).
  function queueNext(from) {
    const cur = st ? st.index : -1, to = from > cur ? cur + 1 : cur;
    if (from !== cur && from !== to) cmd('move', { from, to });
    toast('Playing next');
  }
  function closeSongMenu() { if (smenu) smenu.classList.add('hidden'); }
  const smShow = (k, on) => { const el = $(`[data-sm=${k}]`, smenu); if (el) { el.classList.toggle('hidden', !on); el.classList.toggle('flex', on); } };
  function openSongMenu(btn) {
    smId = +btn.dataset.id; smRow = btn.closest('[data-song-id]'); smBtn = btn;
    const inPl = !!(smRow && smRow.parentElement && smRow.parentElement.dataset.plremove);
    smShow('plremove', inPl);
    // From the queue: like, remove from it, and go to the album or artist.
    const inQueue = !!(smRow && smRow.dataset.qidx != null);
    const on = liked.has(smId) ? liked.get(smId) : btn.dataset.starred === '1';
    smShow('like', inQueue); $('[data-sm=like] span', smenu).textContent = on ? 'Remove from Liked' : 'Like';
    smShow('qremove', inQueue);
    smShow('album', inQueue && +btn.dataset.album > 0); smShow('artist', inQueue && +btn.dataset.artist > 0);
    smenu.classList.remove('hidden');
    const r = btn.getBoundingClientRect(), w = smenu.offsetWidth, h = smenu.offsetHeight;
    smenu.style.left = Math.max(8, Math.min(innerWidth - w - 8, r.right - w)) + 'px';
    smenu.style.top = (r.bottom + h + 8 > innerHeight ? Math.max(8, r.top - h - 4) : r.bottom + 4) + 'px';
  }
  if (smenu) {
    document.addEventListener('click', (e) => {
      const b = e.target.closest('[data-action=song-menu]');
      if (b) { e.stopPropagation(); if (!smenu.classList.contains('hidden') && smId === +b.dataset.id) closeSongMenu(); else openSongMenu(b); return; }
      if (!e.target.closest('#songmenu')) closeSongMenu();
    }, true);
    document.addEventListener('keydown', (e) => { if (e.key === 'Escape') closeSongMenu(); });
    for (const el of [$('#main'), $('#queue-body'), $('#fp-queue-body')]) if (el) el.addEventListener('scroll', closeSongMenu, { passive: true });
    smenu.addEventListener('click', async (e) => {
      const it = e.target.closest('[data-sm]'); if (!it) return; const k = it.dataset.sm; const id = smId; closeSongMenu();
      const inQueue = !!(smRow && smRow.dataset.qidx != null);
      const goTo = (url) => { toggleFull(false); toggleQueue(false); htmx.ajax('GET', url, { target: '#main', swap: 'innerHTML' }).then(() => history.pushState({}, '', B + url)); };
      if (k === 'next' && inQueue) queueNext(+smRow.dataset.qidx);
      else if (k === 'next') { cmd('add_queue', { ids: [id], next: true }); toast('Playing next'); }
      else if (k === 'qremove' && inQueue) { cmd('remove', { index: +smRow.dataset.qidx }); toast('Removed from queue'); }
      else if (k === 'album') goTo('/album/' + smBtn.dataset.album);
      else if (k === 'artist') goTo('/artist/' + smBtn.dataset.artist);
      else if (k === 'like') {
        const on = !(liked.has(id) ? liked.get(id) : smBtn.dataset.starred === '1');
        const r = await fetch(B + '/ui/star', { method: 'POST', headers: { 'Content-Type': 'application/x-www-form-urlencoded', 'HX-Request': 'true' }, body: `kind=song&id=${id}&on=${on ? 1 : 0}` });
        if (!r.ok) { toast('Could not change Liked'); return; }
        liked.set(id, on); smBtn.dataset.starred = on ? '1' : ''; if (fullOpen()) renderFull();
        toast(on ? 'Added to Liked' : 'Removed from Liked');
      }
      else if (k === 'queue') { cmd('add_queue', { ids: [id], next: false }); toast('Added to queue'); }
      else if (k === 'playlist') htmx.ajax('GET', `/ui/playlist-menu?songs=${id}`, { target: '#plmenu', swap: 'innerHTML' });
      else if (k === 'download') { const a = document.createElement('a'); a.href = `${B}/rest/download?id=${id}`; a.download = ''; document.body.appendChild(a); a.click(); a.remove(); }
      else if (k === 'plremove') {
        const t = $('.song-title', smRow).textContent;
        if (!(await confirmDialog({ title: 'Remove from this playlist?', text: `“${t}” will be removed from this playlist. The song stays in your library.`, ok: 'Remove' }))) return;
        const w = smRow.parentElement; const r = await fetch(B + w.dataset.plremove, { method: 'POST', headers: { 'Content-Type': 'application/x-www-form-urlencoded', 'HX-Request': 'true' }, body: 'pos=' + w.dataset.plpos });
        if (r.ok) { toast('Removed from playlist'); setTimeout(() => location.reload(), 350); } else toast('Could not remove (' + r.status + ')');
      }

    });
  }

  // ---------- htmx glue ----------
  const NAV = [['/albums', 'albums'], ['/album', 'albums'], ['/artists', 'artists'], ['/artist', 'artists'], ['/songs', 'songs'], ['/playlists', 'playlists'], ['/playlist', 'playlists'], ['/starred', 'starred'], ['/downloads', 'downloads'], ['/settings', 'settings']];
  function markNav() {
    const p = path(); let key = 'home';
    for (const [pre, k] of NAV) if (p === pre || p.startsWith(pre + '/')) { key = k; break; }
    for (const a of $$('[data-nav]')) { if (a.dataset.nav === key) a.setAttribute('aria-current', 'page'); else a.removeAttribute('aria-current'); }
  }
  document.addEventListener('htmx:afterSettle', () => { markNav(); markPlaying(); });
  document.addEventListener('htmx:historyRestore', () => { markNav(); markPlaying(); });
  document.addEventListener('htmx:afterSwap', (e) => { if (e.detail.target && e.detail.target.id === 'plmenu') e.detail.target.showModal(); });
  document.body.addEventListener('toast', (e) => toast(e.detail.value));
  document.addEventListener('htmx:responseError', (e) => toast(e.detail.xhr.responseText.slice(0, 80) || 'Something went wrong'));
  document.addEventListener('htmx:sendError', () => toast('Network error'));
  document.addEventListener('error', (e) => { const t = e.target; if (t && t.tagName === 'IMG' && (t.hasAttribute('data-cover') || t.id === 'pl-cover')) t.classList.add('hidden'); }, true);
  const dlg = $('#plmenu'); dlg.addEventListener('click', (e) => { if (e.target === dlg) dlg.close(); });
  markNav(); connect();

  // ---------- radio stations: add from the player, edit name / stream / logo / website ----------
  async function rest(method, params, body) {
    const q = new URLSearchParams(Object.assign({ f: 'json', v: '1.16.1', c: 'beesonic-web' }, params || {}));
    const r = await fetch(B + '/rest/' + method + '?' + q, body ? { method: 'POST', body, credentials: 'same-origin' } : { credentials: 'same-origin' });
    const j = (await r.json())['subsonic-response'];
    if (j.status !== 'ok') throw new Error(j.error && j.error.message || 'Request failed');
    return j.beesonic || {};
  }
  let radioInfo = null, radioSong = 0;
  async function radioButton(t) {
    const btn = $('#pl-radio'); if (!btn) return;
    const isRadio = !!t && t.artist === 'Internet Radio';
    btn.classList.toggle('hidden', !isRadio);
    if (!isRadio || radioSong === t.id) return;
    radioSong = t.id; radioInfo = null;
    try { radioInfo = await rest('radioInfo', { songId: t.id }); } catch (_) { radioInfo = null; }
    const saved = radioInfo && radioInfo.savedId;
    btn.title = saved ? 'Edit radio' : 'Add radio'; btn.setAttribute('aria-label', btn.title);
    btn.classList.toggle('on', !!saved);
  }
  const rdlg = $('#radiodlg'); let rdId = 0, rdFile = null;
  function rdShow(cover) { const p = $('#rd-preview'); if (cover) { p.src = cover.startsWith('/') ? B + cover : cover; p.classList.remove('hidden'); } else { p.classList.add('hidden'); p.removeAttribute('src'); } }
  async function radioEdit(id) {
    if (!rdlg) return;
    try {
      const r = await rest('radioGet', { id });
      rdId = r.id; rdFile = null; $('#rd-file').value = '';
      $('#rd-name').value = r.name || ''; $('#rd-url').value = r.url || ''; $('#rd-cover').value = (r.cover || '').startsWith('/') ? '' : (r.cover || ''); $('#rd-home').value = r.homepage || '';
      rdShow(r.cover); $('#rd-err').classList.add('hidden'); rdlg.showModal();
    } catch (err) { toast(err.message); }
  }
  if (rdlg) {
    $('#pl-radio').addEventListener('click', async () => {
      if (!st || !st.track) return;
      try {
        if (radioInfo && radioInfo.savedId) { radioEdit(radioInfo.savedId); return; }
        const r = await rest('radioAdd', { songId: st.track.id });
        toast('Radio added'); radioSong = 0; radioButton(st.track); radioEdit(r.id);
      } catch (err) { toast(err.message); }
    });
    $('#rd-file').addEventListener('change', (e) => { rdFile = e.target.files[0] || null; if (rdFile) rdShow(URL.createObjectURL(rdFile)); });
    $('#rd-cover').addEventListener('input', (e) => { if (!rdFile) rdShow(e.target.value.trim()); });
    $('#rd-cancel').addEventListener('click', () => rdlg.close());
    $('#rd-save').addEventListener('click', async () => {
      const err = $('#rd-err'); err.classList.add('hidden');
      try {
        const cur = await rest('radioGet', { id: rdId });
        const typed = $('#rd-cover').value.trim();
        // An uploaded logo stays unless a new URL was typed.
        const cover = typed || ((cur.cover || '').startsWith('/') ? cur.cover : '');
        await rest('radioSave', { id: rdId, name: $('#rd-name').value.trim(), url: $('#rd-url').value.trim(), cover, homepage: $('#rd-home').value.trim() });
        if (rdFile) { const fd = new FormData(); fd.append('id', rdId); fd.append('file', rdFile); await rest('radioLogo', {}, fd); }
        rdlg.close(); toast('Station saved'); radioSong = 0; if (st && st.track) radioButton(st.track);
        if (location.pathname.replace(B, '') === '/' && window.htmx) htmx.ajax('GET', B + '/', { target: '#main', select: '#main', swap: 'outerHTML' });
      } catch (e2) { err.textContent = e2.message; err.classList.remove('hidden'); }
    });
    $('#rd-delete').addEventListener('click', async () => {
      if (!confirm('Delete this radio station?')) return;
      try { await rest('radioDelete', { id: rdId }); rdlg.close(); toast('Station deleted'); radioSong = 0; if (st && st.track) radioButton(st.track);
        if (location.pathname.replace(B, '') === '/' && window.htmx) htmx.ajax('GET', B + '/', { target: '#main', select: '#main', swap: 'outerHTML' }); } catch (e2) { toast(e2.message); }
    });
  }
})();

// Profile: picture and names, on the Settings page (the page is swapped in, so the listeners sit on the document).
(function () {
  const $ = (q) => document.querySelector(q);
  async function call(method, params, body) {
    const q = new URLSearchParams(Object.assign({ f: 'json', v: '1.16.1', c: 'beesonic-web' }, params || {}));
    const r = await fetch((document.documentElement.dataset.base || '') + '/rest/' + method + '?' + q, { method: 'POST', body: body || null, credentials: 'same-origin' });
    const j = (await r.json())['subsonic-response'];
    if (j.status !== 'ok') throw new Error(j.error && j.error.message || 'Request failed');
  }
  const say = (t) => { const n = $('#pf-notice'); if (n) n.textContent = t; };
  document.addEventListener('change', async (e) => {
    if (!e.target || e.target.id !== 'pf-file' || !e.target.files[0]) return;
    const fd = new FormData(); fd.append('file', e.target.files[0]); e.target.value = '';
    try { await call('setAvatar', {}, fd); say('Picture saved.'); location.reload(); } catch (err) { say(err.message); }
  });
  document.addEventListener('click', async (e) => {
    if (!e.target.closest || !e.target.closest('#pf-remove')) return;
    try { await call('deleteAvatar'); say('Picture removed.'); location.reload(); } catch (err) { say(err.message); }
  });
  document.addEventListener('submit', async (e) => {
    if (!e.target || e.target.id !== 'pf-form') return;
    e.preventDefault();
    const f = new FormData(e.target);
    try { await call('setProfile', { firstName: f.get('firstName'), lastName: f.get('lastName') }); say('Saved.'); } catch (err) { say(err.message); }
  });
})();
