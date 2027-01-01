// Following a ride: what to do now, and alerts when it's time to leave, get on and get off.
import { h, replace, badge, mark, button, icon, open, page, back, backTo, toast } from './ui.js';
import { ask, now, freshPositions, measureWalks, inTime } from './core.js';
import * as store from './store.js';
import * as location from './location.js';
import { TileMap, drawAnswer, allPoints } from './map.js';
import { openTrip, walkingDirections } from './trip.js';
import { openMap } from './maps.js';
import { openLift, openTremp } from './road.js';
import { HERE } from './places.js';
import { searchFor } from './app.js';

const LOOK_EVERY = 3000;
const NEWS_EVERY = 30;

let view = null; // the latest answer about the ride
let screen = null;
let stopFollowing = null;
let timer = null;
let newsAt = 0;
let awake = null;
let sound = null;

/** The ride under way for the first screen, or null. */
export function rideNow() {
  if (view && !view.over) return { headline: view.headline, detail: view.detail };
  const kept = store.get('ride');
  return kept && kept.until > now() ? { headline: 'Carry on your ride', detail: `To ${kept.name}` } : null;
}

const place = () => {
  const found = location.recent(90);
  return {
    here: found ? [found.lat, found.lon] : undefined, speed: found?.speed ?? -1, bearing: found?.bearing ?? -1,
    hasLocation: !location.isDenied() && !!location.recent(600), isLooking: location.isLooking(),
  };
};

export async function startRide(trip, aboard = false) {
  allowSound();
  begin(await ask('startRide', { trip, aboard, ...place() }));
}

/** Goes back to the ride, or picks it up again after the app was closed. */
export async function resumeRide() {
  allowSound();
  if (view && !view.over) return showRide();
  const { ok } = await ask('resumeRide', { saved: store.get('ride').text });
  if (!ok) {
    store.set('ride', null);
    return toast('That ride is over');
  }
  begin(await ask('ride', place()));
}

function begin(answer) {
  newsAt = 0;
  stopFollowing ||= location.follow();
  clearInterval(timer);
  timer = setInterval(() => { if (!document.hidden) look(); }, LOOK_EVERY);
  update(answer);
  if (!view.over) showRide();
  look();
}

async function look() {
  if (!view || view.over) return;
  update(await ask('ride', place()));
  if (now() - newsAt < NEWS_EVERY || !view) return;
  newsAt = now();
  await Promise.all([freshPositions(), measureAround(false)]);
  if (view && !view.over) update(await ask('rideNews', place()));
}

/** Gets the real walks that the ride needs next. */
async function measureAround(isLost) {
  const answer = await ask('ridePlaces', { ...place(), isLost });
  if (answer) await inTime(measureWalks(answer.places));
}

async function tell(what) {
  update(await ask(what, place()));
}

function update(answer) {
  if (!answer) return;
  view = answer;
  for (const alert of answer.alerts) sayAlert(alert);
  if (answer.over) {
    store.set('ride', null);
    finish();
  } else {
    store.set('ride', { text: answer.saved, until: answer.until, name: answer.name });
  }
  screen?.draw();
}

function finish() {
  clearInterval(timer);
  stopFollowing?.();
  stopFollowing = null;
  letSleep();
}

async function endRide() {
  await ask('endRide');
  view = null;
  store.set('ride', null);
  finish();
  back();
}

/** Browsers only play sound that a tap has started. */
function allowSound() {
  if (!sound) {
    try {
      // Plays even when the phone is on silent, as an alarm would.
      if (navigator.audioSession) navigator.audioSession.type = 'transient';
      sound = new (window.AudioContext || window.webkitAudioContext)();
    } catch {
      sound = null;
    }
  }
  sound?.resume();
}

function beep() {
  if (!sound || !store.get('sound')) return;
  sound.resume();
  [0, 0.28, 0.56].forEach((after, i) => {
    const at = sound.currentTime + after;
    const tone = sound.createOscillator();
    const volume = sound.createGain();
    tone.type = 'square';
    tone.frequency.value = i === 2 ? 1175 : 880;
    volume.gain.setValueAtTime(0.0001, at);
    volume.gain.exponentialRampToValueAtTime(0.35, at + 0.02);
    volume.gain.exponentialRampToValueAtTime(0.0001, at + 0.24);
    tone.connect(volume).connect(sound.destination);
    tone.start(at);
    tone.stop(at + 0.25);
  });
}

/** Fills the screen, so that it's seen at a glance. */
function sayAlert({ title, text }) {
  beep();
  screen?.toNow();
  document.querySelector('.alarm')?.remove();
  const alarm = h('div.alarm', { role: 'alert' }, h('h2', null, title), h('p', null, text), button('OK', () => alarm.remove()));
  document.getElementById('app').append(alarm);
}

async function stayAwake() {
  if (awake || !navigator.wakeLock) return;
  try {
    awake = await navigator.wakeLock.request('screen');
    awake.addEventListener('release', () => { awake = null; });
  } catch {
    // The screen turns off as usual.
  }
}

function letSleep() {
  awake?.release();
  awake = null;
}

function showRide() {
  if (screen?.element.isConnected) return backTo(screen, () => screen.toNow());
  const main = page('Your ride', h('button.icon.accent', { style: 'width:auto;padding:0 12px;font-size:16px;font-weight:500', onclick: endRide }, 'End ride'));
  const content = h('div');
  const map = new TileMap({ height: 340 });
  main.list.append(content, map.element);
  let shownStep = -1; // -1 follows the current one
  let fitted = false;
  let drawnTrip = 0;
  let centre = null;

  const steps = () => view.steps || [];
  const index = () => shownStep < 0 ? view.at : shownStep;
  const go = by => {
    const next = index() + by;
    if (next < 0 || next >= steps().length) return;
    shownStep = next === view.at ? -1 : next;
    fitted = false;
    draw();
  };

  let touch = null;
  content.addEventListener('touchstart', event => { touch = event.touches[0]; }, { passive: true });
  content.addEventListener('touchend', event => {
    if (!touch) return;
    const [dx, dy] = [event.changedTouches[0].clientX - touch.clientX, event.changedTouches[0].clientY - touch.clientY];
    // A swipe from the very edge is the phone's own way back.
    if (Math.abs(dx) > 60 && Math.abs(dx) > 2 * Math.abs(dy) && touch.clientX > 24) go(dx < 0 ? 1 : -1);
    touch = null;
  });

  function counter(note) {
    const arrow = (glyph, label, by) => {
      const element = icon(glyph, label, () => go(by));
      element.disabled = index() + by < 0 || index() + by >= steps().length;
      return element;
    };
    return h('div.steps', { class: note ? 'away' : '' }, arrow('‹', 'The step before', -1),
      h('span', null, `Step ${index() + 1} of ${steps().length}${note}`), arrow('›', 'The next step', 1));
  }

  function step(item) {
    return [
      counter(item.done ? ': done' : ': still to come'),
      h('div.now', { style: 'padding-top:14px' },
        h('h2.muted', { style: 'font-size:28px' }, item.headline),
        item.badge && h('div.row', { style: 'margin-top:10px' }, badge(item.badge, 20), item.mark && h('span.medium', { class: item.live ? 'live' : 'muted' }, item.mark)),
        h('p', null, item.detail),
        item.warning && h('p.warn.medium', { style: 'font-size:17px' }, item.warning),
        item.next && h('p.next', null, item.next)),
      button(`Back to now: ${view.headline}`, () => toNow(), true),
    ];
  }

  function current() {
    const { impact, tremp } = view;
    return [
      counter(''),
      h('div.now', null,
        h('h2', { class: view.act ? 'act' : '' }, view.headline),
        view.badge && h('div.row', { style: 'margin-top:10px' }, badge(view.badge, 20), mark(view.live)),
        h('p', null, view.detail),
        view.walkWarning && h('p.warn.medium', { style: 'font-size:17px' }, view.walkWarning),
        view.warning && h('p.warn.medium', { style: 'font-size:17px' }, view.warning),
        view.next && h('p.next', null, view.next)),
      impact && h('div.block', { style: 'margin:0 0 2px;padding:12px 16px' },
        h('div.warn.bold', { style: 'font-size:18px' }, impact.title), h('div', null, impact.text),
        impact.better && h('button.button.main', { style: 'width:100%;margin:10px 0 0', onclick: () => tell('takeBetterWay') }, 'Take this way')),
      h('div.block.row', { style: 'margin:0;padding:10px 16px' }, h('div.bold.grow', { style: 'font-size:22px' }, view.arrive),
        h('span.muted.medium', null, view.arriveIn)),
      location.isDenied() && h('div.pad.warn.medium', { style: 'font-size:15px' }, 'Location is off, so this goes by the timetable and live buses.'),
      tremp && h('button.block', { style: 'margin-top:12px', onclick: () => openTremp(tremp) }, h('div.medium.accent', null, tremp.title), h('div.small', null, tremp.text)),
      view.target && h('a.button.main', { style: 'text-decoration:none', href: walkingDirections(...view.target), target: '_blank', rel: 'noopener' }, 'Walking directions'),
      h('div.pair', { style: 'flex-wrap:wrap;margin-top:8px' }, actions().map(([name, act]) =>
        h('button.button', { style: 'flex:1 0 calc(50% - 2px)', onclick: act }, name))),
    ];
  }

  function actions() {
    const missed = async () => {
      toast('Looking for the next best way…');
      await measureAround(true);
      tell('missed');
    };
    return [
      view.canBoard && ["I'm on it", () => tell('boarded')],
      view.canMiss && ['I missed it', missed],
      view.canGetLift && ['I got a ride', gotLift],
      view.riding && ['I got off', () => tell('gotOff')],
      view.canAddLift && ["I'm getting a ride", addLift],
      view.canGetIn && ["I'm in the car", () => tell('gotIn')],
      view.canGetOut && ['I got out', () => tell('gotOut')],
      view.canGoWithoutCar && ['No ride after all', goWithoutCar],
      ['All the steps', () => openTrip(view.trip)],
    ].filter(Boolean);
  }

  async function goWithoutCar() {
    toast('Looking for the best way by bus…');
    await measureAround(true);
    tell('goWithoutCar');
  }

  /** A ride after the bus that the user is on. */
  async function addLift() {
    const bus = await ask('rideBus');
    if (bus) planLift(bus.from, bus);
  }

  async function gotLift() {
    const found = await location.locate();
    if (!found) return toast('Still finding where you are');
    planLift([found.lat, found.lon], null);
  }

  function planLift(start, bus) {
    const goal = view.end;
    openLift({ from: HERE, to: { name: view.name, lat: goal[0], lon: goal[1] }, ends: [...start, ...goal], when: null, arriveBy: false, isNewDriver: true, bus });
  }

  function toNow() {
    if (shownStep < 0) return;
    shownStep = -1;
    fitted = false;
    draw();
  }

  function ended() {
    letSleep();
    map.element.hidden = true;
    return h('div', { style: 'padding-top:24px' },
      h('div.pad.bold', { style: 'font-size:32px' }, view?.arrived ? "You're there" : 'This ride has ended'),
      button('Where to next?', () => searchFor(null), true));
  }

  function draw() {
    if (touch) return;
    if (!view || view.over) return replace(content, ended());
    if (drawnTrip !== view.trip) {
      if (drawnTrip) shownStep = -1;
      drawnTrip = view.trip;
      fitted = false;
    }
    if (shownStep >= steps().length || shownStep === view.at) shownStep = -1;
    const item = steps()[shownStep];
    replace(content, item ? step(item) : current(), h('div', { style: 'height:12px' }));
    drawAnswer(map, view.map);
    const user = location.recent(300);
    map.setUser(user);
    if (fitted) {
      // Follows the user until the map is moved by hand.
      if (!item && user && centre && map.lat === centre.lat && map.lon === centre.lon) {
        map.moveTo(user.lat, user.lon, map.zoom);
        centre = { lat: map.lat, lon: map.lon };
      }
      return;
    }
    fitted = true;
    centre = null;
    if (item) {
      const points = item.points.flat().map(value => value * 1e6);
      if (points.length === 2) map.moveTo(points[0] / 1e6, points[1] / 1e6, 16);
      else map.fit(points);
    } else if (user) {
      map.moveTo(user.lat, user.lon, 15);
      centre = { lat: map.lat, lon: map.lon };
    } else {
      map.fit(allPoints(view.map));
    }
  }

  map.ontap = () => view?.trip && openMap({ trip: view.trip });
  screen = {
    element: main.element, draw, toNow,
    shown: () => { if (view && !view.over) stayAwake(); draw(); },
    hidden: letSleep,
  };
  open(screen);
}

