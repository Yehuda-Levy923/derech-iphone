// The map tab, and maps of one trip, line or stop.
import { h, replace, stop, badge, button, page, open, openSheet, closeSheet } from './ui.js';
import { ask, freshPositions } from './core.js';
import * as store from './store.js';
import * as location from './location.js';
import { TileMap, drawAnswer, allPoints } from './map.js';
import { openStop, openRun } from './browse.js';
import { searchFor } from './app.js';

const STOPS_FROM = 14.3;

export const element = h('div.fill', { style: 'display:flex;flex-direction:column', hidden: true });

let map = null;
let following = null;
let centred = false;
let timer = null;

export function shown() {
  if (!map) {
    map = new TileMap({ ontap: tapped, onmove: soon });
    const last = store.get('lastPlace');
    if (last) map.moveTo(last.lat, last.lon, 15);
    drawBar();
  }
  following ||= location.follow(place => {
    map.setUser(place);
    if (place && !centred) {
      centred = true;
      map.moveTo(place.lat, place.lon, 15);
    }
  });
  refresh();
}

export function hidden() {
  following?.();
  following = null;
}

export async function refresh() {
  await load();
  if (store.get('mapBuses') && await freshPositions()) await load();
}

function drawBar() {
  const toggle = (key, name) => h('button', {
    class: store.get(key) ? 'on' : '', 'aria-pressed': String(store.get(key)),
    onclick: () => { store.set(key, !store.get(key)); drawBar(); refresh(); },
  }, name);
  replace(element, h('div.segments', { style: 'margin:0' }, toggle('mapBuses', 'Live buses'), toggle('mapStops', 'Stops')), map.element);
}

function soon() {
  clearTimeout(timer);
  timer = setTimeout(load, 180);
}

async function load() {
  if (!map?.width) return;
  const withStops = store.get('mapStops') && map.zoom >= STOPS_FROM;
  const { stops, buses, status } = await ask('area', { box: map.box(), stops: withStops, buses: store.get('mapBuses') });
  map.say([store.get('mapBuses') && status, store.get('mapStops') && !withStops && 'Zoom in for stops'].filter(Boolean).join('. '));
  map.show({ markers: markers(stops, buses) });
}

const markers = (stops, buses) => [
  ...stops.map(item => ({ ...item, kind: 'stop', color: '#0b4da2' })), ...buses.map(bus => ({ ...bus, kind: 'bus' })),
];

function tapped(marker) {
  if (!marker) return;
  if (marker.kind === 'bus') showBus(marker);
  else showStop(marker.i);
}

function showBus(bus) {
  openSheet('Bus',
    h('div.pad', null, h('div.row', null, badge(bus.badge, 20), h('div.medium', null, 'to ', h('bdi', null, bus.to))),
      h('div.live', { style: 'margin-top:8px' }, `● live, ${bus.delay}`), h('div', null, 'Next stop: ', stop(bus.next, true))),
    button('All its stops', () => closeSheet(() => openRun(bus)), true));
}

async function showStop(index) {
  const item = await ask('stopOnMap', { stop: index, here: location.here() });
  openSheet(item.stop.name,
    h('div.pad', { style: 'padding-top:0' }, h('div.small.muted', null, `Stop ${item.stop.code}, `, h('bdi', null, item.subtitle), item.distance && `, ${item.distance}`),
      item.departures.map(departure => h('div.row', { style: 'margin-top:8px' }, badge(departure.badge, 15),
        h('span.medium', { class: departure.live ? 'live' : '' }, (departure.live ? '● ' : '○ ') + departure.in), h('span.one', null, 'to ', h('bdi', null, departure.to))))),
    button('Go here', () => closeSheet(() => searchFor({ name: item.stop.name, detail: item.stop.city, code: item.stop.code, lat: item.stop.lat, lon: item.stop.lon })), true),
    button('All departures', () => closeSheet(() => openStop(item.stop))));
}

/** A map of a trip, of a line or one of its buses, or around a stop. */
export function openMap({ trip = -1, day = 0, pattern = -1, stop: at = null }) {
  let fitted = false;
  const view = page('Map');
  const big = new TileMap({
    ontap: tapped,
    onmove: () => { if (at) load(); },
  });
  view.list.remove();
  view.element.append(h('div.fill', { style: 'display:flex' }, big.element));

  async function load() {
    if (at) {
      if (!big.width) return;
      const { stops, buses } = await ask('area', { box: big.box(), stops: big.zoom >= STOPS_FROM, buses: true });
      return big.show({ markers: markers(stops, buses) });
    }
    const answer = pattern >= 0 ? await ask('pattern', { pattern, trip, day }) : (await ask('trip', { trip })).map;
    if (!answer) return;
    if (answer.badge) replace(view.heading, badge(answer.badge, 18), '  to ', h('bdi', null, answer.to));
    big.say(answer.status);
    drawAnswer(big, answer);
    if (!fitted) {
      fitted = true;
      big.fit(allPoints(answer));
    }
  }

  let end;
  if (at) {
    replace(view.heading, h('bdi', null, at.name));
    big.moveTo(at.lat, at.lon, 16.5);
  }
  open({
    element: view.element,
    shown: () => {
      end = location.follow(place => big.setUser(place));
      big.setUser(location.recent(300));
      load();
      freshPositions().then(changed => changed && load());
    },
    hidden: () => end(),
    refresh: async () => {
      await freshPositions();
      load();
    },
  });
}

