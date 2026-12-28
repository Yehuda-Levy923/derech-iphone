// What the app remembers. It never leaves the phone.

const DEFAULTS = {
  walk: 1000, change: 120, pace: 1, trains: true, aim: 0, early: 120, tremp: false, discount: 0, hebrew: false,
  learn: true, footpaths: true, sound: true,
  lastHome: false, home: null, homeFrom: null,
  savedPlaces: [], recentPlaces: [], starredBuses: [], starredLines: [], starredStops: [], recentBuses: [],
  ride: null, bestHours: null, bestDays: 31, lastPlace: null, askedPlace: false, mapStops: true, mapBuses: true,
};
const MOST_RECENT = 12;

let state = { ...DEFAULTS };
try {
  state = { ...DEFAULTS, ...JSON.parse(localStorage.getItem('derech') || '{}') };
} catch {
  // Starts afresh if the stored text is damaged.
}

export const get = key => state[key];

export function set(key, value) {
  state[key] = value;
  try {
    localStorage.setItem('derech', JSON.stringify(state));
  } catch {
    // Storage is full or off: it still holds until the app is closed.
  }
}

/** Adds or removes, and answers whether it is now in the list. */
export function toggle(key, value) {
  const list = state[key];
  const has = list.includes(value);
  set(key, has ? list.filter(item => item !== value) : [...list, value]);
  return !has;
}

export function remember(key, value) {
  set(key, [value, ...state[key].filter(item => item !== value)].slice(0, 8));
}

const same = (a, b) => Math.abs(a.lat - b.lat) < 1e-5 && Math.abs(a.lon - b.lon) < 1e-5;

export const isSaved = place => state.savedPlaces.some(other => same(other, place));

export function savePlace(place, name) {
  set('savedPlaces', [...state.savedPlaces.filter(other => !same(other, place)), { ...place, name }]);
  set('recentPlaces', state.recentPlaces.filter(other => !same(other, place)));
}

export function forgetPlace(place) {
  set('savedPlaces', state.savedPlaces.filter(other => !same(other, place)));
}

export function usedPlace(place) {
  if (place.here || isSaved(place)) return;
  set('recentPlaces', [place, ...state.recentPlaces.filter(other => !same(other, place))].slice(0, MOST_RECENT));
}

const hour = new Intl.DateTimeFormat([], { hour: 'numeric' }).resolvedOptions();

/** The choices that routes depend on. */
export const forEngine = () => ({
  walk: state.walk, change: state.change, pace: state.pace, trains: state.trains, aim: state.aim, early: state.early,
  tremp: state.tremp, discount: state.discount, hebrew: state.hebrew, learn: state.learn, twelveHour: !!hour.hour12,
});
