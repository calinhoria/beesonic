// beesonic YouTube backend helper using YouTube.js (https://ytjs.dev) with a BotGuard PO token from bgutils-js,
// set up as in BgUtils' Node example (https://github.com/LuanRT/BgUtils/blob/main/examples/index.ts).
//
// Long-running: beesonic writes one JSON request per line on stdin and reads one reply per line on stdout.
//   {"n":1,"cmd":"url","id":"<video id>"}  -> {"n":1,"url":"...","mime":"audio/mp4","size":123}
//   {"n":2,"cmd":"info","id":"<video id>"} -> {"n":2,"info":{title,uploader,upload_date,description,categories,thumbnail,duration}}
//   failures                               -> {"n":..,"error":"..."}
// It exits when stdin closes. Needs youtubei.js, bgutils-js and jsdom installed next to it (node_modules).
import { createInterface } from 'node:readline';
import { BotGuardClient, getChallenge } from 'bgutils-js/botguard';
import { buildURL, getHeaders, USER_AGENT } from 'bgutils-js/utils';
import { WebPoMinter } from 'bgutils-js/webpo';
import { JSDOM } from 'jsdom';
import Innertube, { Log, Platform, UniversalCache } from 'youtubei.js';

// stdout carries replies only
const out = process.stdout;
console.log = console.info = console.warn = console.debug = console.error;
Log.setLevel(Log.Level.ERROR);

Platform.shim.eval = async (data) => new Function(data.output)();

const requestKey = 'O43z0dpjhgX20SCx4KAo';
const dom = new JSDOM('<!DOCTYPE html><html lang="en"><head><title></title></head><body></body></html>', {
  url: 'https://www.youtube.com/', referrer: 'https://www.youtube.com/', userAgent: USER_AGENT
});
Object.assign(globalThis, { window: dom.window, document: dom.window.document, location: dom.window.location, origin: dom.window.origin });
if (!Reflect.has(globalThis, 'navigator')) Object.defineProperty(globalThis, 'navigator', { value: dom.window.navigator });

// session: the PO token minter and the Innertube session (player for deciphering). It is renewed in the background
// a few minutes before the integrity token expires, so requests never wait for one; after a failure it is renewed
// at once.
let session = null;

async function newSession() {
  const t0 = Date.now();
  const challenge = await getChallenge({ fetchFunction: fetch, requestKey });
  const js = challenge.interpreterJavascript?.privateDoNotAccessOrElseSafeScriptWrappedValue;
  if (!js) throw new Error('BotGuard interpreter javascript not available');
  new Function(js)();
  const bg = await BotGuardClient.create({ program: challenge.program, globalName: challenge.globalName, globalObject: globalThis });
  const webPoSignalOutput = [];
  const snapshot = await bg.snapshot({ webPoSignalOutput });
  const res = await fetch(buildURL('GenerateIT', true), { method: 'POST', headers: getHeaders(), body: JSON.stringify([requestKey, snapshot]) });
  const [integrityToken, estimatedTtlSecs, mintRefreshThreshold, websafeFallbackToken] = await res.json();
  const minter = await WebPoMinter.create({ integrityToken, estimatedTtlSecs, mintRefreshThreshold, websafeFallbackToken }, webPoSignalOutput);
  const yt = await Innertube.create({ cache: new UniversalCache(false) });
  const life = Math.max(60, Math.min((estimatedTtlSecs || 3600) - (mintRefreshThreshold || 0), 6 * 3600));
  console.error(`session ready in ${(Date.now() - t0) / 1000}s, renewed in ${Math.round(life / 60)} min`);
  return { minter, yt, until: Date.now() + life * 1000 };
}

function renew() {
  const p = newSession();
  session = p;
  p.then(schedule, () => { if (session === p) session = null; });
}

let renewTimer = null;
function schedule(s) {
  clearTimeout(renewTimer);
  renewTimer = setTimeout(() => {
    newSession().then((n) => { session = Promise.resolve(n); schedule(n); },
      (e) => { console.error('session renewal:', e?.message || e); schedule({ until: Date.now() + 6 * 60 * 1000 }); });
  }, Math.max(30 * 1000, s.until - Date.now() - 5 * 60 * 1000));
}

// getSession returns the current session, renewing it once when it expired or is the one a request failed with
// (stale), however many requests ask at the same time.
async function getSession(stale) {
  if (!session) renew();
  let s = await session;
  if (s === stale || Date.now() > s.until) {
    if ((await session) === s) renew();
    s = await session;
  }
  return s;
}

async function audioURL(s, id) {
  const pot = await s.minter.mintAsWebsafeString(id);
  const info = await s.yt.getBasicInfo(id, { client: 'YTMUSIC' });
  const f = info.chooseFormat({ type: 'audio', quality: 'best', format: 'mp4' });
  const url = `${await f.decipher(s.yt.session.player)}&pot=${encodeURIComponent(pot)}`;
  return { url, mime: (f.mime_type || '').split(';')[0], size: Number(f.content_length) || 0 };
}

// info uses the WEB client: its title, owner and date are the ones yt-dlp reports (YTMUSIC gives the song title).
async function videoInfo(s, id) {
  const i = await s.yt.getInfo(id, { client: 'WEB' });
  const b = i.basic_info;
  const mf = i.page?.[0]?.microformat;
  const when = new Date(mf?.publish_date || mf?.upload_date || '');
  const owner = i.secondary_info?.owner?.author;
  // a collaboration shows "X and 3 more"; yt-dlp's uploader lists every channel of its Collaborators dialog
  const collab = (owner?.endpoint?.payload?.panelLoadingStrategy?.inlineContent?.dialogViewModel?.customContent
    ?.listViewModel?.listItems || []).map((it) => it.listItemViewModel?.title?.content?.trim()).filter(Boolean);
  return {
    title: b.title || '',
    uploader: collab.length ? collab.join(', ') : owner?.name || b.author || '',
    upload_date: isNaN(when) ? '' : when.toISOString().slice(0, 10).replace(/-/g, ''),
    description: b.short_description || '',
    categories: b.category ? [b.category] : [],
    thumbnail: b.thumbnail?.[0]?.url || '',
    duration: b.duration || 0,
  };
}

async function handle(req) {
  const run = req.cmd === 'url' ? audioURL : req.cmd === 'info' ? (s, id) => videoInfo(s, id).then((info) => ({ info })) : null;
  if (!run) throw new Error(`unknown cmd ${req.cmd}`);
  const s = await getSession();
  try {
    return await run(s, req.id);
  } catch (e) { // a stale player or token: once more with a new session
    console.error(`${req.cmd} ${req.id}: ${String(e?.message || e).split('\n')[0]}; retrying with a new session`);
    return await run(await getSession(s), req.id);
  }
}

// At most 2 requests are worked on at once (each parses a whole YouTube page); the rest wait their turn, so a
// burst (a playlist, plays, prefetches) cannot run the helper out of memory. Audio URLs go first: a listener waits
// for those, while info is only needed to save the file.
const SLOTS = 2;
let running = 0;
const waiting = [], waitingInfo = [];
async function limited(urgent, fn) {
  if (running >= SLOTS) await new Promise((r) => (urgent ? waiting : waitingInfo).push(r));
  else running++;
  try {
    return await fn();
  } finally {
    const next = waiting.shift() || waitingInfo.shift();
    if (next) next(); // the slot passes on
    else running--;
  }
}

createInterface({ input: process.stdin }).on('line', async (line) => {
  let req;
  try { req = JSON.parse(line); } catch { return; }
  let reply;
  const t0 = Date.now();
  try {
    reply = { n: req.n, ...(await limited(req.cmd === 'url', () => handle(req))) };
  } catch (e) {
    reply = { n: req.n, error: String(e?.message || e).split('\n')[0] };
  }
  const took = (Date.now() - t0) / 1000;
  if (took > 3 || reply.error) console.error(`${req.cmd} ${req.id}: ${took}s${reply.error ? ' ' + reply.error : ''}`);
  out.write(JSON.stringify(reply) + '\n');
}).on('close', () => process.exit(0));

getSession().catch((e) => console.error('session:', e?.message || e)); // warm up
