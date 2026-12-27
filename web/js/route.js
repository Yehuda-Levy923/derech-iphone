// The first screen, and the results of a search.
import { h, replace, stop, chips, mark, button, icon, segments, open, toast } from './ui.js';
import { ask, askLive, now, freshPositions, freshArrivals, freshWalks, useSettings } from './core.js';
import * as store from './store.js';
import * as location from './location.js';
import { placeFinder, choosePlace, placeName, pointOf, HERE, boardRow } from './places.js';
import { pickTime } from './time.js';
import { openTrip } from './trip.js';
import { startRide, rideNow, resumeRide } from './ride.js';
import { openAboard, openLift, openTremp } from './road.js';
import { openNextBus, openNextTimes } from './nextbus.js';
import { openSettings } from './settings.js';

const AIMS = ['Fastest', 'Least walking', 'Fewest changes', 'Safest', 'Easiest'];
const LEAVE_NOW = 0;
const LEAVE_AT = 1;
const ARRIVE_BY = 2;

export const element = h('div.fill', { style: 'display:flex;flex-direction:column' });

let from = HERE;
let to = null;
let mode = LEAVE_NOW;
let chosen = null; // the time picked: { at, name }
let aim = null; // picked for this search only
let results = null;
let message = '';
let ends = null;
let turn = 0;
let searchedAt = 0;
let busy = false;
let finder = null;
let resultsList = null;
let following = null;

export function shown() {
  if (location.wasAsked()) following ||= location.follow();
  if (to) refresh();
  else renderStart();
}

export function hidden() {
  following?.();
  following = null;
}

export const isIdle = () => !to;

export function refresh() {
  if (!to) return renderStrip();
  if (mode === LEAVE_NOW && !busy && now() - searchedAt > 28) search(false);
}

/** What stays above the places on the first screen. */
const strip = h('div');
let starred = null;
let lastWay = null;
let lastWayAt = 0;

function renderStart() {
  to = null;
  results = null;
  if (!finder) {
    finder = placeFinder({
      hint: 'Where to?', onpick: place => goTo(place), onbus: board => openNextTimes({ id: board.id }),
      header: h('div', null, strip,
        h('div.pair', null,
          h('button', { onclick: () => openNextBus() }, h('div.accent.medium', { style: 'font-size:19px' }, 'Next bus'),
            h('div.muted', { style: 'font-size:15px' }, "When it's at your stop")),
          h('button', { onclick: () => openAboard(null) }, h('div.accent.medium', { style: 'font-size:19px' }, "I'm on a bus"),
            h('div.muted', { style: 'font-size:15px' }, 'Pick your bus, then where to'))),
        button('Choose on the map', () => choosePlace('Where to?', place => goTo(place), { map: true }))),
    });
  }
  replace(element,
    h('div.where', null, finder.field, icon('⋮', 'Settings', openSettings)),
    h('button.muted', { style: 'padding:6px 30px 10px;font-size:15px', onclick: () => choosePlace('Where from?', place => { from = place; renderStart(); }) },
      'from ', h('bdi', null, placeName(from)), '  ▾'),
    h('div.list', null, finder.list));
  finder.render();
  renderStrip();
}

async function renderStrip() {
  if (to) return;
  drawStrip();
  const ids = store.get('starredBuses');
  if (ids.length) {
    askLive('starred', () => ({ ids, here: location.here() }), answer => {
      starred = answer.boards;
      drawStrip();
    }, () => !to);
  } else {
    starred = null;
  }
  loadLastWay();
}

async function loadLastWay() {
  const home = store.get('home');
  if (!store.get('lastHome') || !home) {
    lastWay = null;
    return;
  }
  if (now() - lastWayAt < 600) return;
  const start = store.get('homeFrom') || store.get('lastPlace');
  if (!start) return;
  lastWayAt = now();
  lastWay = await ask('lastWayHome', { from: [start.lat, start.lon], home: [home.lat, home.lon], name: home.name.toLowerCase() === 'home' ? 'home' : home.name });
  if (!to) drawStrip();
}

export const forgetLastWay = () => { lastWayAt = 0; };

function drawStrip() {
  const riding = rideNow();
  replace(strip,
    riding && h('button.block.strong', { onclick: () => resumeRide() },
      h('div.bold', { style: 'font-size:20px' }, riding.headline), h('div.one', null, riding.detail, '  ›')),
    starred?.length > 0 && h('div.divided', { style: 'margin-bottom:8px' },
      starred.map(board => boardRow(board, () => openNextTimes({ id: board.id })))),
    lastWay && h('button.block', { onclick: () => lastWay.trip && openTrip(lastWay.trip) },
      h('div.medium', { class: lastWay.soon ? 'warn' : '' }, lastWay.title),
      h('div.small.muted', null, lastWay.text, ' From ', h('bdi', null, store.get('homeFrom')?.name || 'where the app last saw you'),
        '. ○ Scheduled times.')));
}

/** Searches for a way to a place. */
export function goTo(place, start) {
  if (start) from = start;
  to = place;
  aim = null;
  mode = LEAVE_NOW;
  results = null;
  message = '';
  renderSearch();
  search(true);
}

function leave() {
  turn++;
  busy = false;
  finder?.clear();
  renderStart();
}

function renderSearch() {
  resultsList = h('div.list');
  replace(element,
    h('div.bar', null, icon('‹', 'Back', leave),
      h('div.grow', null,
        h('button.one', { style: 'font-size:21px;font-weight:700;width:100%', onclick: () => choosePlace('Where to?', place => goTo(place), { withHere: true }) },
          h('bdi', null, to.name)),
        h('button.one.muted', { style: 'font-size:15px;width:100%;padding:4px 0', onclick: () => choosePlace('Where from?', place => { from = place; again(); }) },
          to.code && `stop ${to.code}, `, 'from ', h('bdi', null, placeName(from)))),
      icon('⇅', 'Swap', () => { [from, to] = [to, from]; again(); })),
    resultsList);
  renderResults();
}

function again() {
  results = null;
  message = '';
  renderSearch();
  search(true);
}

function setMode(next) {
  if (next === LEAVE_NOW) {
    mode = next;
    again();
    return;
  }
  const at = chosen && mode !== LEAVE_NOW ? chosen.at
    : next === ARRIVE_BY ? Math.floor((now() + 7200) / 900) * 900 : Math.floor((now() + 1800) / 300) * 300;
  pickTime(next === ARRIVE_BY ? 'Arrive by' : 'Leave at', at, time => {
    mode = next;
    chosen = time;
    again();
  });
}

/** Answers with what's known first, and improves it as live times and streets come in. */
async function search(fresh) {
  const mine = ++turn;
  const current = () => mine === turn && to;
  busy = true;
  if (fresh) {
    results = null;
    message = 'Working out the best way…';
    if ((from.here || to.here) && !location.recent(120)) message = 'Finding where you are…';
    renderResults();
  }
  const [start, goal] = [await pointOf(from), await pointOf(to)];
  if (!current()) return;
  following ||= location.follow();
  if (!start || !goal) {
    busy = false;
    message = location.isDenied()
      ? 'Location is off for Derech. Turn it on in Settings > Privacy > Location Services > Safari Websites, or tap “from” and choose a place.'
      : "Couldn't find where you are. Tap “from” and choose a place.";
    return renderResults();
  }
  message = 'Working out the best way…';
  if (fresh) renderResults();
  ends = [...start, ...goal];
  const when = mode === LEAVE_NOW ? now() : chosen.at;
  const near = Math.abs(when - now()) < 7200;
  const show = async finished => {
    const answer = await ask('results', { finished });
    if (!current()) return;
    if (!answer.results.length && !finished) return;
    results = answer;
    message = answer.message || '';
    searchedAt = now();
    renderResults();
  };
  try {
    let found = await ask('search', {
      from: start, to: goal, name: to.here ? 'where you are' : to.name, when, arriveBy: mode === ARRIVE_BY,
      aim: aim ?? store.get('aim'),
    });
    if (!current()) return;
    if (fresh) await show(false);
    if (near) {
      if (await freshPositions()) found = await searchAgain(current, found);
      if (current() && await freshArrivals(found.codes)) found = await searchAgain(current, found);
      if (!current()) return;
      await show(false);
    }
    await finish(current, show);
    if (current() && await freshWalks(found.walks)) {
      await searchAgain(current, found);
      await finish(current, show);
    }
  } catch (error) {
    if (!current()) return;
    message = `Something went wrong: ${error.message}`;
    renderResults();
  } finally {
    if (current()) {
      busy = false;
      renderResults();
    }
  }
}

const searchAgain = (current, before) => current() ? ask('searchAgain') : before;

async function finish(current, show) {
  for (let i = 0; i < AIMS.length && current(); i++) await ask('compare', { aim: i });
  if (current()) await show(true);
  if (current() && store.get('tremp')) {
    await ask('findTremps');
    if (current()) await show(true);
  }
}

async function changeAim(next) {
  aim = next;
  results = null;
  message = 'Working out the best way…';
  resultsList.scrollTop = 0;
  await search(true);
}

function renderResults() {
  if (!to || !resultsList) return;
  const scroll = resultsList.scrollTop;
  const riding = rideNow();
  replace(resultsList,
    riding && h('button.block.strong', { onclick: () => resumeRide() },
      h('div.bold', { style: 'font-size:20px' }, riding.headline), h('div.one', null, riding.detail, '  ›')),
    h('div', { style: 'height:12px' }),
    segments(['Leave now', 'Leave at', 'Arrive by'], mode, setMode),
    mode !== LEAVE_NOW && h('button.button', { style: 'margin-top:2px', onclick: () => setMode(mode) }, chosen.name, '  ▾'),
    message && h('div', { style: 'padding:28px 16px 0;font-size:18px' }, message),
    results && drawResults());
  resultsList.scrollTop = scroll;
}

function drawResults() {
  const [best, ...others] = results.results;
  if (!best) return null;
  const used = results.aim;
  return [
    results.notice && h('div.pad.bad.medium', null, results.notice),
    topResult(best),
    best.rides > 0 && best.departure - now() < 7200 && h('button.button.main', { style: 'margin-top:0', onclick: () => startRide(best.id) }, 'Start ride'),
    results.tremps?.map(offer => h('button.block', { onclick: () => openTremp(offer) },
      h('div.medium.accent', null, offer.title), h('div.small', null, offer.text))),
    results.tremps?.length === 0 && h('div.pad.small.muted', null, 'Trempim: no stop on this way where one beats the bus.'),
    used !== store.get('aim') && button(`Always start with ${AIMS[used].toLowerCase()}`, async () => {
      store.set('aim', used);
      await useSettings();
      toast(`${AIMS[used]} comes first from now on`);
      renderResults();
    }),
    results.also && h('div.pad.small.muted', null, results.also),
    results.choices?.length > 0 && h('div.divided', { style: 'margin-top:6px' }, results.choices.map(choice =>
      h('button.item.row.top', { onclick: () => changeAim(choice.aim) },
        h('div.grow', null, h('div.medium', { style: 'font-size:18px' }, choice.name), h('div.small.muted', null, choice.cost)),
        choice.fare && h('span.price', null, choice.fare.text), h('span.muted', null, '›')))),
    others.length > 0 && h('div.section', null, 'Other ways'),
    h('div.divided', null, others.map(otherResult)),
    best.rides > 0 && h('div.pad.muted', { style: 'font-size:13px' }, h('span.live', null, '● live'), '     ○ timetable only',
      busy && '     Checking live buses…'),
    mode !== ARRIVE_BY && button('Later', () => {
      const last = Math.max(0, ...results.results.filter(trip => !trip.fewerRides && trip.rides).map(trip => trip.departure));
      if (!last) return;
      ask('time', { at: last + 60 }).then(time => {
        mode = LEAVE_AT;
        chosen = time;
        again();
      });
    }),
    button("I'm getting a ride part of the way", () => openLift({ from, to, ends, when: mode === LEAVE_NOW ? null : chosen, arriveBy: mode === ARRIVE_BY })),
  ];
}

function warnings(trip) {
  return trip.warnings.map(({ text, level }) => h('div', { class: level, style: 'margin-top:4px;font-size:15px' }, text));
}

function topResult(trip) {
  return h('button.result', { onclick: () => openTrip(trip.id) },
    results.aim !== 0 && h('div.accent.medium', { style: 'font-size:17px' }, results.aimName),
    results.cost && h('div.muted', { style: 'font-size:15px;margin-bottom:6px' }, results.cost),
    h('div.row', { style: 'align-items:flex-end' }, h('div.length.grow', null, trip.duration),
      h('div.end', null, h('div.small.muted', null, 'arrive'), h('div.arrive', null, trip.arrive))),
    h('div.row', { style: 'align-items:flex-end' }, h('div.grow', null, chips(trip.chips)),
      trip.fare && h('div.price', { style: 'font-size:22px' }, trip.fare.text)),
    h('div.leave', { class: trip.urgent ? 'bad' : '' }, trip.leave),
    trip.first && h('div.row.top', { style: 'margin-top:3px' },
      h('div.grow', null, trip.first.text, stop(trip.first.stop, true)), mark(trip.first.live, true)),
    warnings(trip));
}

function otherResult(trip) {
  return h('button.item', { onclick: () => openTrip(trip.id) },
    h('div.row', null, h('div.bold.grow', { style: 'font-size:20px' }, trip.duration, h('span.muted', { style: 'font-weight:400;font-size:15px' }, `  ${trip.leaveShort}`)),
      h('div', { style: 'font-size:18px' }, h('span.small.muted', null, 'arrive '), h('span.medium', null, trip.arrive))),
    h('div.row', { style: 'margin-top:6px;font-size:16px' }, h('div.grow', null, chips(trip.chips)),
      trip.fare && h('span.price', null, trip.fare.text)),
    trip.first && h('div.small', { style: 'margin-top:4px', class: trip.first.live ? 'live' : 'muted' }, trip.first.live ? '● live' : '○ timetable'),
    warnings(trip));
}
