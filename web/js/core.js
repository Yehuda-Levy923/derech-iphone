// Questions to the route search, which runs in a worker.
import { get, forEngine } from './store.js';
import { still } from './motion.js';

const worker = new Worker(new URL('../engine/worker.js', import.meta.url), { type: 'module' });
const waiting = new Map();
let lastId = 0;

export const state = { timetable: null, onprogress: null };

worker.onmessage = ({ data }) => {
  if ('progress' in data) return state.onprogress?.(data.progress);
  const { done, failed } = waiting.get(data.id);
  waiting.delete(data.id);
  if (data.error) failed(new Error(data.error));
  else done(data.value);
};

function send(message) {
  return new Promise((done, failed) => {
    waiting.set(++lastId, { done, failed });
    worker.postMessage({ id: lastId, ...message });
  });
}

export const ask = (question, args) => send({ question, args });
const run = (job, args) => send({ job, args });

export async function start() {
  // Tests can pretend it is another time.
  const offset = Number(sessionStorage.getItem('clockOffset') || 0);
  return state.timetable = await run('start', { ...forEngine(), clockOffset: offset });
}

export const now = () => Math.floor(Date.now() / 1000) + Number(sessionStorage.getItem('clockOffset') || 0);
export const useSettings = () => ask('settings', { ...forEngine(), clockOffset: Number(sessionStorage.getItem('clockOffset') || 0) });
export const forgetDelays = () => run('forgetDelays');

export async function update() {
  const info = await run('update');
  if (info) state.timetable = info;
  return !!info;
}

export const freshPositions = () => run('positions');
export const freshWalks = unknown => get('footpaths') && unknown?.length ? run('walks', unknown) : Promise.resolve(false);

/** Measures the real walks around places, as latitude and longitude. Answers whether any are new. */
export const measureWalks = async places => get('footpaths') && run('measureWalks', places).catch(() => false);

/** Waits for {@link measureWalks}, but not for long. What comes later is used once it is there. */
export const inTime = walks => Promise.race([walks, new Promise(done => setTimeout(done, 6000, false))]);

export const forgetPlaces = () => run('forgetPlaces');
export const walkServer = () => run('walkServer');

/**
 * Shows an answer straight away, then again with fresh live times.
 *
 * @param current says whether the answer is still wanted
 */
export async function askLive(question, args, render, current = () => true) {
  const show = async () => {
    const answer = await ask(question, args());
    await still();
    if (current()) render(answer);
  };
  await show();
  if (current() && await freshPositions() && current()) await show();
}
