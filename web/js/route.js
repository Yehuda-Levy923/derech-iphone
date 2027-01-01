// The first screen, and the results of a search.
import { h, replace, stop, chips, mark, button, icon, segments, choose, sheetClosed } from './ui.js';
import { ask, askLive, now, freshPositions, freshWalks, measureWalks, inTime, useSettings } from './core.js';
import * as store from './store.js';
import * as location from './location.js';
import { placeFinder, choosePlace, placeName, pointOf, HERE, boardRow } from './places.js';
import { pickTime, pickRange } from './time.js';
import { whenStill } from './motion.js';
import { openTrip } from './trip.js';
import { startRide, rideNow, resumeRide } from './ride.js';
import { openAboard, openLift, openTremp } from './road.js';
import { openNextBus, openNextTimes } from './nextbus.js';
import { openSettings, openTimetable } from './settings.js';
import { RELAY } from './config.js';
import { offered, aimOf, usualAim, searchOrder, FASTEST, CHEAPEST } from './aims.js';

const LEAVE_NOW = 0;
const LEAVE_AT = 1;
const ARRIVE_BY = 2;
const BEST_TIME = 3;
const HALF_HOUR = 1800;

export const element = h('div.fill', { style: 'display:flex;flex-direction:column' });

let from = HERE;
let to = null;
let mode = LEAVE_NOW;
let chosen = null; // the time picked: { at, name }
let range = null; // when to look for the best time: { at, days, start, end, isAnyTime, isSeveralDays, weekdays, name }
let shownTime = null; // the one shown in full, if it isn't the best over several days
let before = LEAVE_NOW; // the mode to go back to from the best time
let aim = null; // picked for this search only
let asked = null; // the last question to the route search
let searchedWith = '';
let results = null;
let message = '';
let ends = null;
let turn = 0;
let searchedAt = 0;
let busy = false;
let checkingWalks = false; // until real walks can't come any more, a guess isn't worth a warning
let finder = null;
let resultsList = null;
let aimRow = null;
let following = null;
const progress = h('div.progress', { style: 'margin:0 16px' }, h('div'));

export function shown() {
  if (location.wasAsked()) following ||= location.follow();
  if (!to) renderStart();
  else if (searchedWith && searchedWith !== searchSettings()) again();
  else refresh();
}

export function hidden() {
  following?.();
  following = null;
}

export const isIdle = () => !to;

const chosenAim = () => aim === null ? usualAim() : aimOf(aim);

/** Everything set that changes which routes are found. */
const searchSettings = () => JSON.stringify(['walk', 'pace', 'change', 'trains', 'discount', 'aim', 'footpaths'].map(store.get));

export function refresh() {
  if (!to) return renderStrip();
  if (mode === LEAVE_NOW && !busy && now() - searchedAt > 28) search(false);
  if (mode === BEST_TIME && !busy) checkBestTime();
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
  await inTime(measureWalks([[start.lat, start.lon], [home.lat, home.lon]]));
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
  asked = null;
  aimRow = null;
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
  drawPage();
}

function again() {
  results = null;
  asked = null;
  aimRow = null;
  shownTime = null;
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
  const current = mode === BEST_TIME ? before : mode;
  const at = chosen && current !== LEAVE_NOW ? chosen.at
    : next === ARRIVE_BY ? Math.floor((now() + 7200) / 900) * 900 : Math.floor((now() + 1800) / 300) * 300;
  pickTime(next === ARRIVE_BY ? 'Arrive by' : 'Leave at', at, time => {
    mode = next;
    chosen = time;
    again();
  });
}

/** Asks for the times to leave between, starting with the last ones or the next four hours. */
function chooseRange() {
  const at = mode === LEAVE_NOW ? now() : mode === BEST_TIME ? range.at : chosen.at;
  const { start, end } = mode === BEST_TIME && !range.isAnyTime ? range : store.get('bestHours') || {};
  pickRange({ at, start, end, ...mode === BEST_TIME && { days: range.days }, weekdays: store.get('bestDays') }, picked => {
    if (!picked.isAnyTime) store.set('bestHours', { start: Math.floor(picked.start / HALF_HOUR) * HALF_HOUR, end: picked.end });
    if (picked.isSeveralDays) store.set('bestDays', picked.weekdays);
    if (mode !== BEST_TIME) before = mode;
    mode = BEST_TIME;
    range = picked;
    again();
  });
}

/** What the best time goes by. */
function chooseKind() {
  const kinds = offered();
  choose('Kind of route', kinds.map(({ name }) => name), kinds.indexOf(chosenAim()), picked => {
    aim = kinds[picked].id;
    again();
  });
}

/** Goes back to one kind of route, at the time that was set before. */
function leaveBestTime(next) {
  mode = before;
  aim = next;
  again();
}

/** Answers with what's known first, and improves it as live times and streets come in. */
async function search(fresh) {
  const mine = ++turn;
  const current = () => mine === turn && to;
  busy = true;
  if (fresh) {
    results = null;
    checkingWalks = store.get('footpaths');
    message = working();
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
  if (fresh) {
    message = working();
    renderResults();
  }
  ends = [...start, ...goal];
  if (mode === BEST_TIME) return searchRange(start, goal, current);
  const when = mode === LEAVE_NOW ? now() : chosen.at;
  const near = Math.abs(when - now()) < 7200;
  const used = chosenAim().id;
  searchedWith = searchSettings();
  asked = { from: start, to: goal, name: to.here ? 'where you are' : to.name, when, arriveBy: mode === ARRIVE_BY, aim: used };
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
    const measured = measureWalks([start, goal]);
    let found = await ask('search', { ...asked, again: !fresh });
    if (!current()) return;
    if (fresh) await show(false);
    const hasNewTimes = near && await freshPositions();
    const hasNewWalks = await inTime(measured);
    if (hasNewTimes || hasNewWalks) found = await searchAgain(current, found, hasNewWalks);
    if (!current()) return;
    if (near || hasNewWalks) await show(false);
    await finish(used, current, show);
    if (!current()) return;
    let hasMoreWalks = !hasNewWalks && await measured;
    // Real walks can bring up other routes, and those have walks of their own.
    for (let round = 0; round < 3 && current(); round++) {
      hasMoreWalks = await freshWalks(found.walks) || hasMoreWalks;
      if (!current() || !hasMoreWalks) break;
      found = await searchAgain(current, found, true);
      await finish(used, current, show);
      hasMoreWalks = false;
    }
  } catch (error) {
    if (!current()) return;
    message = `Something went wrong: ${error.message}`;
    renderResults();
  } finally {
    if (current()) {
      busy = checkingWalks = false;
      renderResults();
    }
  }
}

const working = () => mode === BEST_TIME ? 'Comparing every departure…' : 'Working out the best way…';

/** Finds the best time to leave in the range, a step at a time so that a new search doesn't have to wait. */
async function searchRange(start, goal, current) {
  searchedWith = searchSettings();
  const find = async () => {
    progress.firstChild.style.width = 0;
    await ask('bestDeparture', { from: start, to: goal, name: to.here ? 'where you are' : to.name, aim: chosenAim().id, days: range.days, start: range.start, end: range.end });
    for (let more = true; more && current();) {
      let percent, text;
      await sheetClosed();
      if (!current()) break;
      ({ more, percent, text } = await ask('moreDepartures'));
      if (!current() || results) continue;
      progress.firstChild.style.width = `${percent}%`;
      if (message !== text) {
        message = text;
        renderResults();
      }
    }
    if (!current()) return null;
    const answer = await ask('rangeResults', { shown: shownTime });
    if (!current()) return null;
    results = answer;
    ({ range } = answer);
    message = answer.message || '';
    searchedAt = now();
    renderResults();
    return answer;
  };
  try {
    const measured = measureWalks([start, goal]);
    // Buses that already run may be late. A slow connection shouldn't hold up the rest.
    await Promise.race([freshPositions(), new Promise(done => setTimeout(done, 1500))]);
    // Comparing a whole day twice would take longer than waiting for the walks.
    const hasNewWalks = await inTime(measured);
    if (!current()) return;
    let found = await find();
    if (!found) return;
    let hasMoreWalks = !hasNewWalks && await measured;
    // This takes a while to search again, so only twice.
    for (let round = 0; round < 2 && found && current(); round++) {
      hasMoreWalks = await freshWalks(found.walks) || hasMoreWalks;
      if (!current() || !hasMoreWalks) break;
      found = await find();
      hasMoreWalks = false;
    }
  } catch (error) {
    if (!current()) return;
    message = `Something went wrong: ${error.message}`;
  } finally {
    if (current()) {
      busy = checkingWalks = false;
      renderResults();
    }
  }
}

/** Searches again once the best time has passed or live times have changed. */
async function checkBestTime() {
  if (range.isSeveralDays) {
    // Goes by the timetable alone, so nothing changes until the first of the days.
    if (results && range.at <= now()) again();
    return;
  }
  const trips = results?.results || [];
  if (!trips.length) return;
  if (trips[0].departure < now()) {
    again();
    return;
  }
  if (now() - searchedAt < 45 || !trips.some(trip => trip.departure - now() < 7200)) return;
  searchedAt = now();
  const mine = turn;
  await freshPositions();
  const { current } = await ask('isRangeCurrent');
  if (!current && mine === turn && to && !busy) search(false);
}

const searchAgain = (current, before, walks = false) => current() ? ask('searchAgain', { walks }) : before;

/** Works out every kind of route, and shows each as it is found. */
async function finish(used, current, show) {
  // For the fastest kind this is quick. The others can take longer, so their arrival times come first.
  const last = used === FASTEST ? FASTEST : searchOrder(used).findLast(id => id !== CHEAPEST);
  for (const id of searchOrder(used)) {
    await sheetClosed();
    if (!current()) return;
    await ask('compare', { aim: id });
    if (current()) await show(false);
    if (id === last) await findBestTime(current, show);
  }
  for (let more = true; more && current();) {
    await sheetClosed();
    if (!current()) return;
    ({ more } = await ask('addCheapest'));
    if (current()) await show(!more);
  }
  if (current() && store.get('tremp')) {
    await ask('findTremps');
    if (current()) await show(true);
  }
}

/** Works out whether leaving later is better, a step at a time so that a new search doesn't have to wait. */
async function findBestTime(current, show) {
  if (mode === ARRIVE_BY) return;
  for (let more = true; more && current();) {
    await sheetClosed();
    if (current()) ({ more } = await ask('bestTime'));
  }
  if (current()) await show(false);
}

/** Shows what is already known for another kind of route, and then looks further. */
async function changeAim(next) {
  aim = next;
  message = '';
  resultsList.scrollTop = 0;
  if (!asked) return again();
  const mine = ++turn;
  await ask('changeAim', { ...asked, aim: next });
  const known = await ask('results', { finished: false });
  if (mine !== turn || !to) return;
  results = known;
  if (!known.results.length) message = 'Working out the best way…';
  renderResults();
  search(false);
}

/** Shows another of the best times over several days in full. */
async function showTime(second) {
  const mine = turn;
  shownTime = second;
  const answer = await ask('otherTime', { shown: second });
  if (mine !== turn || !to) return;
  results = answer;
  resultsList.scrollTop = 0;
  drawPage();
}

/** Answers come in while someone may be scrolling. */
const renderResults = whenStill(drawPage);

function drawPage() {
  if (!to || !resultsList) return;
  const scroll = resultsList.scrollTop;
  const aimScroll = aimRow ? aimRow.scrollLeft : -1;
  const riding = rideNow();
  replace(resultsList,
    riding && h('button.block.strong', { onclick: () => resumeRide() },
      h('div.bold', { style: 'font-size:20px' }, riding.headline), h('div.one', null, riding.detail, '  ›')),
    h('div', { style: 'height:12px' }),
    segments(['Leave now', 'Leave at', 'Arrive by'], mode, setMode),
    (mode === LEAVE_AT || mode === ARRIVE_BY) && h('button.button', { style: 'margin-top:2px', onclick: () => setMode(mode) }, chosen.name, '  ▾'),
    drawAims(),
    message && h('div', { style: 'padding:28px 16px 14px;font-size:18px' }, message),
    message && mode === BEST_TIME && busy && !results && progress,
    message && results?.outdated && timetableButton(),
    results && drawResults());
  resultsList.scrollTop = scroll;
  if (aimScroll < 0) {
    const on = aimRow.querySelector('.on');
    if (on) aimRow.scrollLeft = on.offsetLeft - 60;
  } else {
    aimRow.scrollLeft = aimScroll;
  }
}

const timetableButton = () => button('Update the timetable', openTimetable);

/** The kinds of route to choose from, each with when it gets there. */
function drawAims() {
  const chosen = chosenAim();
  const isBest = mode === BEST_TIME;
  const chip = (name, detail, isOn, onclick) =>
    h('button', { class: isOn ? 'on' : '', 'aria-pressed': String(isOn), onclick }, h('div.medium', null, name), detail && h('div.small', null, detail));
  const kinds = offered().map(({ id, name }) => isBest
    ? chip(name, null, false, () => leaveBestTime(id))
    : chip(name, results?.choices.find(choice => choice.aim === id)?.result || '…', id === chosen.id, () => { if (id !== chosen.id) changeAim(id); }));
  kinds.push(chip('Best time', !isBest && 'pick times', isBest, chooseRange));
  aimRow = h('div.aims', null, kinds);
  if (isBest) {
    return [aimRow, h('div.ranges', null, button([range.name, '  ▾'], chooseRange), button([chosen.name, '  ▾'], chooseKind))];
  }
  return [aimRow, chosen !== usualAim() && button(`Always start with ${chosen.name.toLowerCase()}`, () => {
    store.set('aim', chosen.id);
    useSettings();
    searchedWith = searchSettings();
    renderResults();
  })];
}

/** Said only once no real walk can come any more. A walk that is too short means a missed bus. */
const walkWarning = isGuess => isGuess && !checkingWalks
  && h('div.pad.warn.medium', { style: 'font-size:15px;padding-bottom:0' }, '~ is a straight-line guess. The real walk can be longer, so leave early.');

function drawResults() {
  if (results.acrossDays) return drawAcrossDays(results.acrossDays);
  const [best, ...others] = results.results;
  if (!best) return null;
  return [
    results.notice && [h('div.pad.medium', { class: results.outdated ? 'bad' : 'warn', style: 'padding-bottom:0' }, results.notice), timetableButton()],
    walkWarning(best.isGuess),
    topResult(best),
    best.rides > 0 && best.departure - now() < 7200 && h('button.button.main', { style: 'margin-top:0', onclick: () => startRide(best.id) }, 'Start ride'),
    results.tremps?.map(offer => h('button.block', { onclick: () => openTremp(offer) },
      h('div.medium.accent', null, offer.title), h('div.small', null, offer.text))),
    results.tremps?.length === 0 && h('div.pad.small.muted', null, 'No tremp beats the bus on this way.'),
    others.length > 0 && h('div.section', null, mode === BEST_TIME ? 'At other times' : 'Other ways'),
    h('div.divided', null, others.map(otherResult)),
    best.rides > 0 && h('div.pad.muted', { style: 'font-size:13px' }, h('span.live', null, '● live'), '     ○ timetable only',
      !checkingWalks && others.some(trip => trip.isGuess) && '     ~ straight-line guess',
      checkingWalks ? '     Checking the walks…' : busy && RELAY && mode !== BEST_TIME ? '     Checking live buses…' : results.problem && h('div', null, results.problem)),
    (mode === LEAVE_NOW || mode === LEAVE_AT) && button('Later', () => {
      const last = Math.max(0, ...results.results.filter(trip => !trip.fewerRides && trip.rides).map(trip => trip.departure));
      if (!last) return;
      ask('time', { at: last + 60 }).then(time => {
        mode = LEAVE_AT;
        chosen = time;
        again();
      });
    }),
    button("I'm getting a ride", async () => openLift({
      from, to, ends, arriveBy: mode === ARRIVE_BY,
      when: mode === LEAVE_NOW ? null : mode === BEST_TIME ? await ask('time', { at: Math.max(now(), range.at) }) : chosen,
    })),
  ];
}

/** The best time over several days: the time to leave, how it does on each day, and other times. */
function drawAcrossDays({ leaveAt, arrive, average, price, usual, missed, days, others, isGuess }) {
  const warn = text => text && h('div.warn', { style: 'margin-top:4px;font-size:15px' }, text);
  return [
    results.notice && [h('div.pad.medium.warn', { style: 'padding-bottom:0' }, results.notice), timetableButton()],
    walkWarning(isGuess),
    h('div.result', null,
      h('div.row', { style: 'align-items:flex-end' },
        h('div', { style: 'flex:none' }, h('div.small.muted', null, 'leave'), h('div.leaving', null, leaveAt)),
        h('div.grow.end', null, h('div.small.muted', null, 'arrive'), h('div.arrive', { style: 'font-size:20px' }, arrive.replace(/ (?=[AP]M)/g, '\u00a0')))),
      h('div.row', { style: 'align-items:flex-end' }, h('div.leave.grow', null, average), price && h('div.price', { style: 'font-size:22px' }, price)),
      usual && h('div.muted', { style: 'font-size:15px;margin-top:2px' }, usual),
      warn(missed)),
    h('div.section', null, 'On each day'),
    h('div.divided', null, days.map(day => h(day.id ? 'button.item' : 'div.item', { onclick: day.id && (() => openTrip(day.id)) },
      h('div.row', { style: 'font-size:18px' }, h('div.grow.medium', null, day.name),
        day.arrive && h('div', null, h('span.small.muted', null, 'arrive '), h('span.medium', null, day.arrive))),
      day.chips && h('div.row', { style: 'margin-top:6px;font-size:16px' }, h('div.grow', null, chips(day.chips)),
        h('div.medium.accent', { style: 'font-size:15px' }, day.duration)),
      warn(day.risk || day.problem),
      day.better && h('div.muted', { style: 'margin-top:4px;font-size:15px' }, day.better)))),
    others.length > 0 && h('div.section', null, 'At other times'),
    h('div.divided', null, others.map(other => h('button.item', { onclick: () => showTime(other.second) },
      h('div.row', null, h('div.bold.grow', { style: 'font-size:20px' }, other.leaveAt),
        h('div', { style: 'font-size:18px' }, h('span.small.muted', null, 'arrive '), h('span.medium', null, other.arrive))),
      h('div.medium.accent', { style: 'margin-top:3px;font-size:15px' }, other.isBest && 'Best time, ', other.average),
      warn(other.missed), warn(other.isRisky && 'Easy to miss a bus')))),
  ];
}

function warnings(trip) {
  return trip.warnings.map(({ text, level }) => h('div', { class: level, style: 'margin-top:4px;font-size:15px' }, text));
}

function topResult(trip) {
  const best = results.bestTime;
  const upper = [
    results.comparison && h('div.muted', { style: 'font-size:15px;margin-bottom:6px' }, results.comparison),
    h('div.row', { style: 'align-items:flex-end' },
      mode === BEST_TIME ? h('div.grow', null, h('div.small.muted', null, 'leave'), h('div.leaving', null, trip.leaveAt)) : h('div.length.grow', null, trip.duration),
      h('div.end', null, h('div.small.muted', null, 'arrive'), h('div.arrive', null, trip.arrive))),
    h('div.row', { style: 'align-items:flex-end' }, h('div.grow', null, chips(trip.chips)),
      trip.fare && h('div.price', { style: 'font-size:22px' }, trip.fare.text)),
    mode === BEST_TIME ? h('div.leave', null, trip.duration) : h('div.leave', { class: trip.urgent ? 'bad' : '' }, trip.leave),
  ];
  const lower = [
    trip.first && h('div.row.top', { style: 'margin-top:3px' },
      h('div.grow', null, trip.first.text, stop(trip.first.stop, true)), mark(trip.first.live, true)),
    warnings(trip),
  ];
  const show = { onclick: () => openTrip(trip.id) };
  if (best?.trip) {
    return h('div.result', null, h('button', show, upper),
      h('button.better', { onclick: () => openTrip(best.trip) }, h('div.bold.accent', { style: 'font-size:18px' }, best.title), h('div', null, best.text)),
      h('button', show, lower));
  }
  const line = mode === BEST_TIME ? results.usual : best ? best.none : busy && trip.rides > 0 && mode !== ARRIVE_BY && 'Better time: …';
  return h('button.result', show, upper, line && h('div.muted', { style: 'font-size:15px;margin:2px 0 4px' }, line), lower);
}

function otherResult(trip) {
  const [first, second] = mode === BEST_TIME ? [trip.leaveAt, trip.duration] : [trip.duration, trip.leaveShort];
  return h('button.item', { onclick: () => openTrip(trip.id) },
    h('div.row', null, h('div.bold.grow', { style: 'font-size:20px' }, first, h('span.muted', { style: 'font-weight:400;font-size:15px' }, `  ${second}`)),
      h('div', { style: 'font-size:18px' }, h('span.small.muted', null, 'arrive '), h('span.medium', null, trip.arrive))),
    h('div.row', { style: 'margin-top:6px;font-size:16px' }, h('div.grow', null, chips(trip.chips)),
      trip.fare && h('span.price', null, trip.fare.text)),
    trip.first && h('div.small', { style: 'margin-top:4px', class: trip.first.live ? 'live' : 'muted' }, trip.first.live ? '● live' : '○ timetable'),
    warnings(trip));
}
