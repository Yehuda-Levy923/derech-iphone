// One trip, step by step.
import { h, replace, stop, badge, button, icon, page, open, section, share } from './ui.js';
import { ask, askLive, freshWalks } from './core.js';
import { still } from './motion.js';
import * as location from './location.js';
import { TileMap, drawAnswer, allPoints } from './map.js';
import { openStop, openRun } from './browse.js';
import { HERE } from './places.js';
import { openMap } from './maps.js';
import { startRide } from './ride.js';
import { searchFor } from './app.js';

export const walkingDirections = (lat, lon) =>
  `https://maps.apple.com/?daddr=${lat.toFixed(6)},${lon.toFixed(6)}&dirflg=w`;

export function openTrip(id) {
  let trip = null;
  let fitted = false;
  const unfolded = new Set();
  let onward = null;
  const view = page('', icon('⇪', 'Share this trip', async () => share((await ask('share', { trip: id })).text)));
  const map = new TileMap({ height: 260 });
  const content = h('div');
  view.list.append(content, map.element);
  const screen = { element: view.element, refresh, every: 20 };

  async function refresh() {
    await askLive('trip', () => ({ trip: id }), draw, () => view.element.isConnected);
    if (await freshWalks(trip?.walks)) await drawAgain();
    // What happens after missing a bus takes a search of its own for each.
    for (let i = 0; i < 6 && view.element.isConnected; i++) {
      const { changed } = await ask('ifMissed', { trip: id, leg: i });
      if (changed) await drawAgain();
    }
  }

  async function drawAgain() {
    const answer = await ask('trip', { trip: id });
    await still();
    if (view.element.isConnected) draw(answer);
  }

  function draw(answer) {
    if (!answer) return;
    trip = answer;
    const last = trip.legs[trip.legs.length - 1];
    replace(view.heading, 'To ', h('bdi', null, trip.name));
    replace(content,
      h('div.pad', null,
        h('div.row', null, h('div.bold.grow', { style: 'font-size:28px' }, trip.times),
          trip.fare && h('div.price', { style: 'font-size:24px' }, trip.fare.text)),
        h('div.muted', null, trip.summary),
        trip.leave && h('div.bold', { style: 'font-size:22px;margin-top:8px', class: trip.urgent ? 'bad' : 'accent' }, trip.leave),
        trip.stay && h('div.small.muted', null, trip.stay)),
      trip.broken && h('div.block', null, h('div.bad.medium', null, trip.broken),
        button('Find another way from here', () => rescue()), onward),
      trip.canStart && h('button.button.main', { onclick: () => startRide(id, trip.startsAboard) }, trip.startsAboard ? "I'm on it: start ride" : 'Start ride'),
      !trip.startsAboard && (trip.aboard || trip.unsure) && button(trip.unsure ? "I'm on it already" : "I'm on the bus", () => startRide(id, true)),
      trip.legs.map(leg => leg.walk ? walk(leg) : leg.car ? car(leg) : ride(leg)),
      (last?.walk || last?.car) && h('div.leg', null, h('div.at', null, trip.arrive), h('div.what', { style: 'border-color:transparent' }, h('div.bold', { style: 'font-size:18px' }, h('bdi', null, trip.name)))),
      trip.note && h('div.pad.small.muted', null, trip.note),
      section('Map'));
    drawAnswer(map, trip.map);
    map.setUser(location.recent(300));
    if (!fitted) {
      fitted = true;
      map.fit(allPoints(trip.map));
    }
  }

  async function rescue() {
    const way = trip.aboard ? await ask('onward', { trip: id }) : null;
    if (way) {
      onward = h('div', null, h('div', null, way.text), button('See it', () => openTrip(way.trip)));
      return draw(trip);
    }
    searchFor({ name: trip.name, lat: trip.end[0], lon: trip.end[1] }, HERE);
  }

  function walk(leg) {
    return h('div.leg.foot', null, h('div.at', null, leg.time), h('div.what', null,
      h('div', null, leg.text, leg.stop ? stop(leg.stop, true) : h('bdi', null, leg.place)),
      leg.warning && h('div.small.warn.medium', null, leg.warning),
      h('div.small.muted', null, leg.distance, '  ',
        h('a.link', { href: walkingDirections(leg.lat, leg.lon), target: '_blank', rel: 'noopener', style: 'text-decoration:none' }, 'Directions'))));
  }

  function car(leg) {
    const name = content => h('div.medium', { style: 'font-size:18px' }, content);
    return [
      h('div.leg.foot', null, h('div.at', null, leg.from), h('div.what', { style: 'border-color:var(--accent)' },
        h('div.small.muted', null, leg.board ? 'Get in the car at' : 'Get in the car'),
        leg.board ? h('button', { onclick: () => openStop(leg.board) }, h('span.medium', { style: 'font-size:18px' }, stop(leg.board, true)))
          : name(leg.start ? h('bdi', null, leg.start) : 'Where you start'),
        leg.driverLeaves && h('div.accent.medium', { style: 'margin-top:4px' }, leg.driverLeaves),
        h('div.small.muted', { style: 'margin-top:4px' }, leg.length))),
      leg.alight && h('div.leg', null, h('div.at', null, leg.until), h('div.what', { style: 'border-color:transparent' },
        h('div.small.muted', null, 'Get out at'),
        h('button', { onclick: () => openStop(leg.alight) }, h('span.medium', { style: 'font-size:18px' }, stop(leg.alight, true))))),
    ];
  }

  const time = (leg, now, before) => h('div.at', null, leg.live && now !== before && h('span.was', null, before),
    h('span', { class: leg.live ? 'live' : '' }, now));

  function ride(leg, i) {
    const key = `${leg.trip} ${leg.at}`;
    const isOpen = unfolded.has(key);
    const color = `border-color:${leg.badge.color}`;
    return [
      leg.change && h('div.leg.foot', null, h('div.at'), h('div.what.medium', { class: leg.change.level, style: 'font-size:15px' }, leg.change.text)),
      h('div.leg', null, time(leg, leg.from, leg.fromScheduled), h('div.what', { style: color },
        h('button', { onclick: () => openStop(leg.board) }, h('span.medium', { style: 'font-size:18px' }, stop(leg.board, true))),
        leg.board.platform && h('div.small', null, `Platform ${leg.board.platform}`),
        h('button.row', { style: 'margin-top:8px;width:100%', onclick: () => openRun(leg) }, badge(leg.badge, 20),
          h('div.grow', null, h('div.one.medium', null, 'to ', h('bdi', null, leg.to)), h('div.one.small.muted', null, h('bdi', null, leg.operator))),
          trip.fare?.rides.length > 1 && h('span.price', null, trip.fare.rides[rideIndex(leg)])),
        h('div.medium', { class: leg.statusLevel, style: 'margin-top:8px;font-size:15px' }, leg.status),
        leg.doubt && h('div.small', { class: leg.doubt.strong ? 'warn' : 'muted' }, leg.doubt.text),
        leg.usual && h('div.small.muted', null, leg.usual),
        leg.missed && h('button.small.muted', { style: 'padding:6px 0;display:block', onclick: () => leg.missedTrip && openTrip(leg.missedTrip) },
          leg.missed, leg.missedTrip && h('span.accent', null, '  See it')),
        h('button.link', { onclick: () => { isOpen ? unfolded.delete(key) : unfolded.add(key); draw(trip); } }, leg.length, isOpen ? '  ▴' : '  ▾'),
        isOpen && leg.between.map(item => h('div.row.small', { class: item.passed ? 'passed' : '', style: 'padding:5px 0' },
          h('span.muted', { style: 'width:44px' }, item.time), stop(item.stop))),
        leg.before && h('div.small.muted', null, 'The stop before yours: ', stop(leg.before)))),
      h('div.leg', null, time(leg, leg.until, leg.untilScheduled), h('div.what', { style: 'border-color:transparent' },
        h('div.small.muted', null, 'Get off at'),
        h('button', { onclick: () => openStop(leg.alight) }, h('span.medium', { style: 'font-size:18px' }, stop(leg.alight, true))))),
    ];
  }

  const rideIndex = leg => trip.legs.filter(other => !other.walk && !other.car).indexOf(leg);

  map.ontap = () => openMap({ trip: id });
  refresh();
  return open(screen);
}
