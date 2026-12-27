// Runs the route search away from the page, and downloads what it needs.
import { RELAY } from '../js/config.js';

const ROUTER = 'https://routing.openstreetmap.de/routed-foot/route/v1/driving/';
const DATA = new URL('../data/', import.meta.url);
const OFFLINE = 'no connection';

let engine;
let files; // where downloads are kept
let positionsAskedAt = 0;
let snapshot = '';
let problem = '';
let delaysKeptAt = 0;
let routerAskedAt = 0;
const arrivalsAskedAt = new Map();

const seconds = () => Date.now() / 1000;
const wait = ms => new Promise(done => setTimeout(done, ms));
const answer = text => {
  const value = JSON.parse(text);
  if (value?.error) throw new Error(value.error);
  return value;
};
const ask = (question, args) => answer(engine.ask(question, JSON.stringify(args || {})));
const use = (kind, about, bytes) => answer(engine.use(kind, about, new Int8Array(bytes)));

async function startEngine() {
  try {
    // Needs WebAssembly with garbage collection: iOS 18.2 and later.
    const { load } = await import('./derech-runtime.js');
    engine = (await load(new URL('derech.wasm', import.meta.url).href)).exports;
  } catch {
    engine = await import('./derech.js');
  }
}

async function get(url, options = {}) {
  const response = await fetch(url, { signal: AbortSignal.timeout?.(options.timeout || 15000), ...options });
  if (!response.ok) throw new Error(`the server answered ${response.status}`);
  return response;
}

const describe = error =>
  error.name === 'TimeoutError' ? 'the server took too long' : error.name === 'TypeError' ? OFFLINE : error.message;

async function stored(name) {
  const response = await files.match(new URL(name, DATA));
  return response || null;
}

const store = (name, body) => files.put(new URL(name, DATA), new Response(body));

async function unpack(bytes) {
  const stream = new Blob([bytes]).stream().pipeThrough(new DecompressionStream('gzip'));
  return new Response(stream).arrayBuffer();
}

/** Reads a stored timetable into the engine. Answers what it is, or null if there is none. */
async function loadTimetable() {
  const info = await (await stored('current.json'))?.json();
  const packed = info && await stored('timetable');
  const fares = info && await stored('fares');
  if (!packed || !fares) return null;
  const bytes = await packed.arrayBuffer();
  use('timetable', '', info.packed ? await unpack(bytes) : bytes);
  use('fares', '', await fares.arrayBuffer());
  for (const kind of ['delays', 'paths']) {
    const kept = await stored(kind);
    if (kept) use(kind, '', await kept.arrayBuffer());
  }
  snapshot = '';
  positionsAskedAt = 0;
  arrivalsAskedAt.clear();
  return info;
}

async function download(url, size) {
  const response = await get(url, { timeout: 300000 });
  const reader = response.body.getReader();
  const parts = [];
  let length = 0;
  for (;;) {
    const { done, value } = await reader.read();
    if (done) break;
    parts.push(value);
    length += value.length;
    postMessage({ progress: Math.min(99, Math.round(length * 100 / size)) });
  }
  return new Blob(parts);
}

/** Fetches a newer timetable if there is one. Answers whether it did. */
async function updateTimetable() {
  const current = await (await stored('current.json'))?.json();
  const latest = await (await get(new URL('latest.json', DATA), { cache: 'no-store' })).json();
  if (current?.id === latest.id) return false;
  const packed = 'DecompressionStream' in self;
  const timetable = await download(
    new URL(packed ? latest.timetable : latest.timetable.replace('.gz', ''), DATA), packed ? latest.size : latest.fullSize);
  const fares = await (await get(new URL(latest.fares, DATA))).blob();
  // The old one goes first so that the phone never has to hold both.
  await files.delete(new URL('current.json', DATA));
  await store('timetable', timetable);
  await store('fares', fares);
  await store('current.json', JSON.stringify({ ...latest, packed }));
  return true;
}

function setProblem(text) {
  if (text === problem) return;
  problem = text;
  ask('problem', { text });
}

/** Gets every bus's position, at most twice a minute. Answers whether anything changed. */
async function positions() {
  if (!RELAY) {
    setProblem("Live times aren't switched on yet, so these are timetable times.");
    return false;
  }
  if (seconds() - positionsAskedAt < 28) return false;
  positionsAskedAt = seconds();
  try {
    const response = await get(`${RELAY}/positions?after=${snapshot}`);
    if (response.status !== 204) {
      const id = response.headers.get('x-snapshot');
      use('positions', id, await response.arrayBuffer());
      snapshot = id;
      keepDelays();
      setProblem('');
      return true;
    }
    setProblem(ask('about').live ? '' : 'The live feed stopped updating');
  } catch (error) {
    setProblem('No live times right now: ' + describe(error));
  }
  return false;
}

function keepDelays() {
  if (seconds() - delaysKeptAt < 600) return;
  delaysKeptAt = seconds();
  store('delays', engine.keep('delays'));
}

/** Gets predictions for these stops. Answers whether there are new ones. */
async function arrivals(codes) {
  const wanted = codes.filter(code => code > 0 && seconds() - (arrivalsAskedAt.get(code) || 0) > 25).slice(0, 30);
  if (!RELAY || !wanted.length) return false;
  wanted.forEach(code => arrivalsAskedAt.set(code, seconds()));
  try {
    const response = await get(`${RELAY}/arrivals?stops=${wanted.join(',')}`, { timeout: 10000 });
    use('arrivals', wanted.join(','), await response.arrayBuffer());
    return true;
  } catch {
    // Positions still give live times.
    return false;
  }
}

/** Looks up the streets between pairs of stops. Answers whether any were found. */
async function walks(pairs) {
  let found = false;
  for (const { stops, from, to } of pairs) {
    await wait(Math.max(0, routerAskedAt + 1000 - Date.now()));
    routerAskedAt = Date.now();
    const points = [from, to].map(([lat, lon]) => `${lon.toFixed(6)},${lat.toFixed(6)}`).join(';');
    try {
      const response = await fetch(`${ROUTER}${points}?overview=full&geometries=polyline&steps=false&alternatives=false`,
        { signal: AbortSignal.timeout?.(10000) });
      // 400 is how it says that there is no way.
      if (!response.ok && response.status !== 400) break;
      use('path', stops, response.ok ? await response.arrayBuffer() : new ArrayBuffer(0));
      found = true;
    } catch {
      break;
    }
  }
  if (found) {
    ask('walksChanged');
    store('paths', engine.keep('paths'));
  }
  return found;
}

const jobs = {
  async start(settings) {
    files = await caches.open('derech-data');
    await startEngine();
    ask('settings', settings);
    const info = await loadTimetable();
    if (info) setTimeout(() => ask('prepare'), 300);
    return info;
  },
  async update() {
    if (!await updateTimetable()) return null;
    const info = await loadTimetable();
    ask('prepare');
    return info;
  },
  async forgetDelays() {
    await files.delete(new URL('delays', DATA));
    use('delays', '', new ArrayBuffer(0));
  },
  positions,
  arrivals,
  walks,
};

onmessage = async ({ data: { id, job, question, args } }) => {
  try {
    postMessage({ id, value: job ? await jobs[job](args) : ask(question, args) });
  } catch (error) {
    postMessage({ id, error: describe(error) });
  }
};
