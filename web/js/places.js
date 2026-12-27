// Choosing a place: by name, from the ones kept, or on the map.
import { h, add, replace, stop, badge, section, input, icon, page, open, back, button, askText, toast } from './ui.js';
import { ask, askLive } from './core.js';
import * as store from './store.js';
import * as location from './location.js';
import { TileMap } from './map.js';

const ADDRESSES = 'https://photon.komoot.io/api/';
const ISRAEL = '34.2,29.4,35.95,33.45';
export const HERE = { name: 'Where you are', here: true };

export const placeName = place => !place || place.here ? 'where you are' : place.name;
export const stopPlace = stop => ({ name: stop.name, detail: stop.city, code: stop.code, lat: stop.lat, lon: stop.lon });

/** A place as a point, or null when the phone's position isn't known. */
export async function pointOf(place) {
  if (!place.here) return [place.lat, place.lon];
  const found = await location.locate();
  return found && [found.lat, found.lon];
}

async function addresses(query) {
  const near = location.recent(3600) || store.get('lastPlace');
  const url = new URL(ADDRESSES);
  url.search = new URLSearchParams({
    q: query, limit: 8, bbox: ISRAEL, lang: store.get('hebrew') ? 'default' : 'en', ...(near && { lat: near.lat.toFixed(2), lon: near.lon.toFixed(2) }),
  });
  const { features } = await (await fetch(url, { signal: AbortSignal.timeout?.(8000) })).json();
  const seen = new Set();
  return features.filter(({ properties }) => properties.countrycode === 'IL' || properties.countrycode === 'PS')
    .map(({ properties: p, geometry }) => {
      const street = [p.street, p.housenumber].filter(Boolean).join(' ');
      // Asked for a house, the address says more than the shop that happens to be in it.
      const name = p.housenumber && query.includes(p.housenumber) ? street : p.name || street;
      return {
        name, detail: [name === street ? p.name : street, p.city || p.town || p.village || p.county].filter(Boolean).join(', '),
        lat: geometry.coordinates[1], lon: geometry.coordinates[0],
      };
    }).filter(place => place.name && !seen.has(place.name + place.detail) && seen.add(place.name + place.detail));
}

/** One bus line at one stop, with its next departures. */
export function boardRow(board, onclick) {
  return h('button.item.row', { onclick },
    badge(board.badge, 18),
    h('div.grow', null,
      h('div.one.medium', null, 'to ', h('bdi', null, board.to)),
      h('div.small.muted.row', null, stop(board.stop), board.distance && h('span', { style: 'flex:none' }, board.distance))),
    h('div.end', null, board.departures.length
      ? board.departures.map((departure, i) =>
        h('div', { class: (i ? 'small' : 'bold') + (departure.live ? ' live' : '') }, (departure.live ? '● ' : '○ ') + departure.in))
      : h('span.small.muted', null, 'none soon')));
}

function placeRow(place, onpick, keep) {
  const saved = store.isSaved(place);
  return h('div.row', null,
    h('button.item.grow', { onclick: () => onpick(place) },
      h('div.one', { style: 'font-size:18px' }, h('bdi', null, place.name), place.code && h('span.code', null, `\u00a0(${place.code})`)),
      place.detail && h('div.one.small.muted', null, h('bdi', null, place.detail))),
    keep && icon(saved ? '★' : '☆', saved ? 'Remove from saved places' : 'Save this place', () => {
      if (saved) {
        store.forgetPlace(place);
        keep();
      } else {
        askText('Save as', place.name, 'Save', name => { store.savePlace(place, name); keep(); });
      }
    }));
}

/**
 * A field and the list under it.
 *
 * @param options.header stays above the list while nothing is typed
 * @param options.onbus takes a bus found by "18 3296"; without it no buses are shown
 */
export function placeFinder({ hint, onpick, onbus, header, withHere }) {
  const list = h('div');
  const field = input(hint, render);
  let last = 0;

  const pick = place => {
    field.blur();
    store.usedPlace(place);
    onpick(place);
  };

  function render() {
    const query = field.value.trim();
    const turn = ++last;
    if (query) return search(query, turn);
    const saved = store.get('savedPlaces');
    const recent = store.get('recentPlaces');
    const home = store.get('home');
    replace(list, header,
      withHere && h('button.item', { onclick: () => pick(HERE) }, h('span.accent.medium', { style: 'font-size:18px' }, 'Where you are')),
      (saved.length > 0 || home) && section('Saved'),
      home && placeRow({ ...home, detail: home.name === 'Home' ? home.detail : 'Home' }, pick),
      saved.map(place => placeRow(place, pick, render)),
      recent.length > 0 && section('Recent'),
      recent.map(place => placeRow(place, pick, render)));
  }

  async function search(query, turn) {
    const current = () => turn === last;
    const buses = h('div.divided');
    const stops = h('div.divided');
    const found = h('div.divided');
    let shown = false;
    const show = () => {
      if (!shown) replace(list, buses, stops, found);
      shown = true;
    };
    const looking = askLive('places', () => ({ query, here: location.here(), buses: !!onbus }), answer => {
      show();
      replace(buses, answer.buses.map(board => boardRow(board, () => onbus(board))));
      replace(stops, answer.stops.map(item => h('button.item', { onclick: () => pick(stopPlace(item)) },
        h('div', { style: 'font-size:18px' }, stop(item)),
        h('div.one.small.muted', null, h('bdi', null, item.city), ', ', item.lines.replace(/ {2}/g, ' · ')))));
    }, current);
    if (query.length < 3 || /^\d+( \d*)?$/.test(query)) return looking;
    // Asks only once typing has paused.
    await new Promise(done => setTimeout(done, 350));
    if (!current()) return;
    let places = [];
    try {
      places = await addresses(query);
    } catch {
      places = null;
    }
    if (!current()) return;
    show();
    replace(found, section('Places'), places
      ? places.length ? places.map(place => placeRow(place, pick)) : h('div.item.muted', null, 'No address by that name')
      : h('div.item.muted', null, "Addresses need a connection. Stops still work without one."));
  }

  render();
  return { field, list, render, clear: () => { field.value = ''; render(); } };
}

/** Opens a screen for choosing a place. */
export function choosePlace(title, onpick, { withHere = true, map = false } = {}) {
  const done = place => back(() => onpick(place));
  if (map) return chooseOnMap(title, onpick);
  const view = page(title);
  const finder = placeFinder({
    hint: title, withHere, onpick: done,
    header: button('Choose on the map', () => chooseOnMap(title, place => back(() => onpick(place)))),
  });
  view.element.insertBefore(h('div.search', null, finder.field), view.list);
  view.list.append(finder.list);
  open({ element: view.element });
  finder.field.focus();
}

function chooseOnMap(title, onpick) {
  const view = page(title);
  let timer;
  const map = new TileMap({
    cross: true,
    ontap: async marker => {
      if (!marker) return;
      const { stop: found } = await ask('stopOnMap', { stop: marker.i });
      back(() => onpick(stopPlace(found)));
    },
    onmove: loadStops,
  });
  const last = location.recent(3600) || store.get('lastPlace');
  if (last) map.moveTo(last.lat, last.lon, 15);
  function loadStops() {
    clearTimeout(timer);
    timer = setTimeout(async () => {
      if (map.zoom < 14.5) return map.show({ markers: [] });
      const { stops } = await ask('area', { box: map.box(), stops: true });
      map.show({ markers: stops.map(item => ({ ...item, kind: 'stop', color: '#0b4da2' })) });
    }, 200);
  }
  view.element.lastChild.remove();
  add(view.element, [
    h('div.fill', { style: 'display:flex' }, map.element),
    h('div', { style: 'padding-bottom:var(--bottom)' },
      h('div.small.muted.pad', { style: 'padding-bottom:0' }, 'Move the map to the place, or tap a stop.'),
      button('Use this place', () => {
        const place = { name: 'Place on the map', detail: `${map.lat.toFixed(5)}, ${map.lon.toFixed(5)}`, lat: map.lat, lon: map.lon };
        store.usedPlace(place);
        back(() => onpick(place));
      }, true)),
  ]);
  const end = location.follow(place => map.setUser(place));
  open({ element: view.element, hidden: end, shown: () => map.resize() });
  if (!last) location.locate(10).then(place => place ? map.moveTo(place.lat, place.lon, 15) : toast('Your location is off'));
}
