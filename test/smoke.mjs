// Starts the built route search with the real timetable and checks that it finds a priced trip.
//
//   node test/smoke.mjs [wasm|js]
import { readFileSync, readdirSync } from 'node:fs';
import { join, resolve } from 'node:path';
import { pathToFileURL } from 'node:url';

const site = resolve('dist');
const kind = process.argv[2] || 'wasm';
const module = name => import(pathToFileURL(join(site, 'engine', name)));
const engine = kind === 'js' ? await module('derech.js')
  : (await (await module('derech-runtime.js')).load(readFileSync(join(site, 'engine/derech.wasm')))).exports;

const ask = (question, args = {}) => check(JSON.parse(engine.ask(question, JSON.stringify(args))));
const use = (what, name) => {
  const bytes = readFileSync(join(site, 'data', name));
  check(JSON.parse(engine.use(what, '', new Int8Array(bytes.buffer, bytes.byteOffset, bytes.length))));
};

function check(answer) {
  if (answer?.error) throw new Error(answer.error);
  return answer;
}

const files = readdirSync(join(site, 'data'));
use('timetable', files.find(name => name.endsWith('.bin') && name.startsWith('timetable')));
use('fares', files.find(name => name.startsWith('fares')));

const latest = JSON.parse(readFileSync(join(site, 'data/latest.json')));
const now = Number(process.env.NOW) || Date.now() / 1000;
ask('settings', { walk: 1000, change: 120, pace: 1, trains: true, aim: 0, early: 120, clockOffset: Math.round(now - Date.now() / 1000) });

// The next Tuesday morning: central Tel Aviv to central Jerusalem.
const { today, daysLeft } = ask('about');
if (daysLeft < 5) throw new Error(`the timetable only covers ${daysLeft} more days`);
const tuesday = new Date((today + 1 + ((4 - today) % 7 + 7) % 7) * 86400000);
const when = tuesday.getTime() / 1000 + 6 * 3600;
ask('search', { from: [32.08, 34.78], to: [31.789, 35.203], name: 'Jerusalem', when, aim: 0 });
for (let aim = 0; aim < 6; aim++) ask('compare', { aim });
while (ask('bestTime').more);
const { results: [best], bestTime } = ask('results', { finished: true });
if (!best) throw new Error('no way from Tel Aviv to Jerusalem');
if (!bestTime) throw new Error('no best time to leave');
ask('bestDeparture', { from: [32.08, 34.78], to: [31.789, 35.203], name: 'Jerusalem', aim: 0, days: [Math.round(tuesday / 86400000)], start: 8 * 3600, end: 12 * 3600 });
while (ask('moreDepartures').more);
if (!ask('rangeResults').results.length) throw new Error('no best time in that range');
const days = [0, 1, 2].map(i => Math.round(tuesday / 86400000) + i);
ask('bestDeparture', { from: [32.08, 34.78], to: [31.789, 35.203], name: 'Jerusalem', aim: 0, days, start: 8 * 3600, end: 12 * 3600 });
while (ask('moreDepartures').more);
if (!ask('rangeResults').acrossDays?.days.length) throw new Error('no best time over several days');
const minutes = (best.arrival - best.departure) / 60;
if (minutes < 30 || minutes > 150) throw new Error(`Tel Aviv to Jerusalem takes ${minutes} minutes`);
if (!(best.fare?.agorot >= 1000)) throw new Error(`Tel Aviv to Jerusalem costs ${best.fare?.text}`);
console.log(`${kind}, timetable ${latest.id}: ${tuesday.toDateString()}, Tel Aviv to Jerusalem in ${best.duration}, ${best.fare.text}`);
