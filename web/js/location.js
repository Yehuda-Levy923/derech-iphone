// Where the phone is.
import { get, set } from './store.js';

let watch = null;
let startedAt = 0;
let users = 0;
let latest = null;
let denied = false;
const listeners = new Set();

const now = () => Date.now() / 1000;

function found({ coords, timestamp }) {
  denied = false;
  latest = {
    lat: coords.latitude, lon: coords.longitude, accuracy: coords.accuracy,
    speed: coords.speed ?? -1, bearing: coords.heading ?? -1,
    // Safari has used other starting points for this clock.
    at: Math.abs(timestamp / 1000 - now()) < 3600 ? timestamp / 1000 : now(),
  };
  if (!get('lastPlace') || now() - get('lastPlace').at > 60) set('lastPlace', { lat: latest.lat, lon: latest.lon, at: now() });
  for (const listener of listeners) listener(latest);
}

function failed(error) {
  if (error.code !== error.PERMISSION_DENIED) return;
  denied = true;
  stop();
  for (const listener of listeners) listener(null);
}

function stop() {
  if (watch !== null) navigator.geolocation.clearWatch(watch);
  watch = null;
}

function begin() {
  if (watch !== null || !users || document.hidden || !navigator.geolocation) return;
  set('askedPlace', true);
  startedAt = now();
  watch = navigator.geolocation.watchPosition(found, failed, { enableHighAccuracy: true, maximumAge: 5000, timeout: 30000 });
}

document.addEventListener('visibilitychange', () => document.hidden ? stop() : begin());

/** Follows the phone until the answer is called. */
export function follow(listener) {
  users++;
  if (listener) listeners.add(listener);
  begin();
  let on = true;
  return () => {
    if (!on) return;
    on = false;
    listeners.delete(listener);
    if (--users === 0) stop();
  };
}

export const isDenied = () => denied;
export const wasAsked = () => get('askedPlace');

/** The position if it is at most this many seconds old, or null. */
export const recent = age => latest && now() - latest.at < age ? latest : null;

/** Whether the phone has only just begun to find out where it is. */
export const isLooking = () => watch !== null && now() - startedAt < 20 && !recent(90);

/** The same as a latitude and longitude for questions to the route search. */
export function here(age = 900) {
  const place = recent(age);
  return place ? [place.lat, place.lon] : undefined;
}

/** Waits for a position, or null when there won't be one soon. */
export function locate(seconds = 20) {
  if (recent(120)) return Promise.resolve(latest);
  return new Promise(done => {
    let end;
    const finish = place => {
      clearTimeout(timer);
      end();
      done(place);
    };
    const timer = setTimeout(() => finish(null), seconds * 1000);
    denied = false;
    end = follow(finish);
  });
}
