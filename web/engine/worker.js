// Runs the route search away from the page, and downloads what it needs.
import { RELAY } from '../js/config.js';

const ROUTER = 'https://routing.openstreetmap.de/routed-foot/';
const DATA = new URL('../data/', import.meta.url);
const OFFLINE = 'no connection';
const REST = 90;

let engine;
let files; // where downloads are kept
let positionsAskedAt = 0;
let positionsRestUntil = 0;
let snapshot = '';
let problem = '';
let delaysKeptAt = 0;
const router = { nextAt: 0, restUntil: 0, failures: 0, answeredAt: 0, isOff: 0 };
const trace = [];
let measuring = 0;
let measured = Promise.resolve();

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
  for (const kind of ['delays', 'paths', 'doors']) {
    const kept = await stored(kind);
    if (kept) use(kind, '', await kept.arrayBuffer());
  }
  snapshot = '';
  positionsAskedAt = 0;
  positionsRestUntil = 0;
  problem = '';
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
  if (seconds() - positionsAskedAt < 28 || seconds() < positionsRestUntil) return false;
  positionsAskedAt = seconds();
  try {
    const response = await get(`${RELAY}/positions?after=${snapshot}`, { timeout: 8000 });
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
    // Without this, every screen would wait for a relay that is down.
    positionsRestUntil = seconds() + REST;
    const reason = error.name === 'TypeError' && navigator.onLine ? "the live service isn't answering" : describe(error);
    setProblem(`No live times right now: ${reason}`);
  }
  return false;
}

function keepDelays() {
  if (seconds() - delaysKeptAt < 600) return;
  delaysKeptAt = seconds();
  store('delays', engine.keep('delays'));
}

/**
 * Asks the walking server, and waits for its turn: the server allows one request a second. Answers null if it can't
 * work this one out. When it refuses or doesn't answer, it is left alone for a while.
 */
async function askRouter(request) {
  if (Date.now() < router.restUntil) throw new Error('leaving the walking server alone');
  const send = async () => {
    const turn = Math.max(Date.now(), router.nextAt);
    router.nextAt = turn + 1100;
    await wait(turn - Date.now());
    const began = Date.now();
    const note = result => trace.push(`${new Date(began).toISOString().slice(14, 21)} ${request.slice(0, 5)} ${result} ${Date.now() - began}ms`);
    return fetch(ROUTER + request, { signal: AbortSignal.timeout?.(8000) }).then(
      reply => { note(reply.status); return reply; },
      error => { note(`${error.name} ${error.message} online=${navigator.onLine}`); throw error; });
  };
  let response;
  try {
    // A connection can drop for a moment, so one failure doesn't say much.
    response = await send().catch(error => error.name === 'TypeError' && navigator.onLine ? send() : Promise.reject(error));
  } catch (error) {
    await wait(1100);
    const began = Date.now();
    await fetch(ROUTER + request, { mode: 'no-cors', cache: 'no-store' }).then(
      reply => trace.push(`plain ${reply.type} ${Date.now() - began}ms`), failure => trace.push(`plain ${failure.message} ${Date.now() - began}ms`));
    router.nextAt = Date.now() + 1100;
    restRouter(20);
    throw error;
  }
  if (!response.ok && response.status !== 400) {
    restRouter(Math.max(response.headers.get('retry-after') || 0, [403, 429].includes(response.status) ? 900 : 120));
    throw new Error(`the walking server answered ${response.status}`);
  }
  router.failures = 0;
  router.answeredAt = seconds();
  return response.ok ? response.arrayBuffer() : null;
}

function restRouter(length) {
  router.failures++;
  router.restUntil = Date.now() + length * 1000 * Math.min(8, router.failures);
}

const pointsOf = (places, digits) => places.map(([lat, lon]) => `${lon.toFixed(digits)},${lat.toFixed(digits)}`).join(';');

/** Looks up the way on foot for each of these. Answers whether any were found. */
async function walks(unknown) {
  let found = false;
  for (const { about, from, to } of unknown) {
    // The walks around a place matter more, as they decide which bus to take.
    if (measuring) break;
    try {
      const answer = await askRouter(`route/v1/foot/${pointsOf([from, to], 6)}?overview=full&geometries=polyline&steps=false&alternatives=false`);
      use('path', about, answer || new ArrayBuffer(0));
      found = true;
    } catch {
      break;
    }
  }
  if (found) {
    ask('walksChanged');
    store('paths', engine.keep('paths'));
    store('doors', engine.keep('doors'));
  }
  return found;
}

/** Measures the walks to the stops around these places. Answers whether any are new. */
async function measureWalks(places) {
  const { isOff } = router;
  let found = false;
  ask('measureWalks', { places });
  for (;;) {
    const { points } = ask('nextWalks');
    if (!points || router.isOff !== isOff) break;
    try {
      const answer = await askRouter(`table/v1/foot/${pointsOf(points, 5)}?sources=0&annotations=distance&generate_hints=false`);
      if (router.isOff !== isOff) break;
      if (answer) {
        use('doorWalks', '', answer);
        found = true;
      } else if (!ask('tooManyWalks').again) {
        break;
      }
    } catch {
      break;
    }
  }
  if (found) store('doors', engine.keep('doors'));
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
  walks,
  // One at a time.
  measureWalks(places) {
    measuring++;
    const mine = measured.then(() => measureWalks(places)).finally(() => { measuring--; });
    measured = mine.catch(() => {});
    return mine;
  },
  async forgetPlaces() {
    router.isOff++;
    await files.delete(new URL('doors', DATA));
    use('doors', '', new ArrayBuffer(0));
  },
  walkServer: () => ({ answeredAt: router.answeredAt, isResting: Date.now() < router.restUntil, trace }),
};

onmessage = async ({ data: { id, job, question, args } }) => {
  try {
    postMessage({ id, value: job ? await jobs[job](args) : ask(question, args) });
  } catch (error) {
    postMessage({ id, error: describe(error) });
  }
};
