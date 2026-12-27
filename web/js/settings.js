// Settings, and where everything comes from.
import { h, replace, button, section, segments, page, open, choose, toast } from './ui.js';
import { ask, useSettings, update, forgetDelays, state } from './core.js';
import * as store from './store.js';
import { choosePlace } from './places.js';
import { forgetLastWay } from './route.js';
import { version } from './app.js';

const AIMS = [
  ['Fastest', 'The soonest arrival'],
  ['Least walking', 'Up to 6 min longer for each minute less on foot'],
  ['Fewest changes', 'Up to 45 min longer for each change less'],
  ['Safest', 'The lowest chance of missing a bus, and the least harm if you do'],
  ['Easiest', 'A bit of each: less walking, fewer changes, less risk'],
];
const PACES = ['Slow', 'Normal', 'Fast'];
const SPEEDS = [0.95, 1.25, 1.6];
const DISCOUNTS = [
  ['Full price', 'No discount'],
  ['Half price', 'Youth, seniors and others with 50% off'],
  ['Student', 'A third off'],
  ['Bus pass', 'A monthly pass without trains, so only trains cost extra'],
  ["Don't show prices", 'For free travel, or a pass that covers everything'],
];

export function openSettings() {
  const view = page('Settings');
  let about = null;
  let updating = '';

  async function change(key, value) {
    store.set(key, value);
    await useSettings();
    draw();
  }

  const row = (title, text, onclick) => h('button.item', { onclick, style: 'min-height:60px' }, h('div', null, title), text && h('div.small.muted', null, text));
  const flip = (title, text, key, onflip) => {
    const on = store.get(key);
    return h('button.item.row', { role: 'switch', 'aria-checked': String(on), onclick: () => (onflip || (value => change(key, value)))(!on) },
      h('div.grow', null, h('div', null, title), h('div.small.muted', null, text)), h('span.switch', { class: on ? 'on' : '' }));
  };
  const pick = (title, key, values, names, text) => row(title, text(store.get(key)), () =>
    choose(title, names, values.indexOf(store.get(key)), i => change(key, values[i])));

  const walk = straight => {
    const metres = straight * 1.3;
    const distance = metres < 1000 ? `${Math.round(metres / 10) * 10} m` : `${(metres / 1000).toFixed(1)} km`;
    return `${distance}, about ${Math.round(metres / SPEEDS[store.get('pace')] / 60)} min`;
  };

  function chooseHome(then) {
    choosePlace('Where is home?', place => {
      const last = store.get('lastPlace');
      if (place.here && !last) return toast("The app doesn't know where you are yet");
      store.set('home', place.here ? { name: 'home', detail: '', lat: last.lat, lon: last.lon } : place);
      forgetLastWay();
      then?.();
      draw();
    });
  }

  function flipLastHome(on) {
    forgetLastWay();
    if (on && !store.get('home')) return chooseHome(() => store.set('lastHome', true));
    change('lastHome', on);
  }

  async function updateNow() {
    updating = 'Looking for a newer one…';
    state.onprogress = percent => { updating = `Downloading, ${percent}%`; draw(); };
    draw();
    try {
      toast(await update() ? 'The timetable is up to date' : 'You already have the newest timetable');
    } catch (error) {
      toast(`Couldn't update: ${error.message}`);
    }
    state.onprogress = null;
    updating = '';
    about = await ask('about');
    draw();
  }

  function draw() {
    if (!view.element.isConnected) return;
    const scroll = view.list.scrollTop;
    const home = store.get('home');
    const info = state.timetable;
    const minutes = seconds => seconds ? `${seconds / 60} min` : 'None';
    replace(view.list,
      section('Routes'),
      pick('Usual kind of route', 'aim', [0, 1, 2, 3, 4], AIMS, aim => AIMS[aim].join('. ')),
      pick('Prices', 'discount', [0, 1, 2, 3, 4], DISCOUNTS, discount => DISCOUNTS[discount].join('. ')),
      pick('Longest walk', 'walk', [300, 500, 1000, 1500, 2000], [300, 500, 1000, 1500, 2000].map(metres => `Up to ${walk(metres)}`),
        metres => `To, from and between stops: ${walk(metres)}`),
      pick('Walking pace', 'pace', [0, 1, 2], PACES, pace => PACES[pace]),
      pick('Spare time at each change', 'change', [0, 60, 120, 180, 300, 600], [0, 60, 120, 180, 300, 600].map(minutes),
        seconds => seconds ? `At least ${minutes(seconds)}` : 'None: any change that works on paper'),
      flip('Use trains', 'Israel Railways as well as buses and light rail', 'trains'),
      flip('Real footpaths between stops', "Times each change by the streets, from OpenStreetMap. Only the two stops are sent, never where you are or where you're going", 'footpaths'),
      flip('Trempim', "Says when a ride from a stop on the way would beat the bus, and until when it's worth trying. Never counted in the arrival time", 'tremp'),
      section('Alerts during a ride'),
      flip('Sound', "Beeps when it's time to leave, get on or get off. Keep Derech open: an iPhone stops web apps when the screen is off", 'sound'),
      pick('Time to spare at the first stop', 'early', [0, 120, 300, 600], [0, 120, 300, 600].map(minutes),
        seconds => seconds ? `Told to leave ${minutes(seconds)} before you have to` : 'None: told to leave at the last moment'),
      section('First screen'),
      flip('Last way home', home ? `To ${home.name}: the last way of the day, also before Shabbat and holidays` : 'Shows the last way of the day, also before Shabbat and holidays', 'lastHome', flipLastHome),
      home && row('Home', [home.name, home.detail].filter(Boolean).join(', '), () => chooseHome()),
      home && row('From', store.get('homeFrom')?.name || 'Wherever the app last saw you', () => choosePlace('Where from?', place => {
        store.set('homeFrom', place.here ? null : place);
        forgetLastWay();
        draw();
      })),
      flip('Learn usual delays', `Notes how late lines run while Derech is open. ${about?.delays ? `${about.delays.toLocaleString('en')} averages so far.` : 'Nothing learned yet.'}`, 'learn', async on => {
        if (!on) await forgetDelays();
        about = await ask('about');
        change('learn', on);
      }),
      row('Clear recent places', null, () => { store.set('recentPlaces', []); store.set('recentBuses', []); toast('Cleared'); }),
      section('Names'),
      segments(['English', 'עברית'], store.get('hebrew') ? 1 : 0, choice => change('hebrew', !!choice)),
      section('Timetable'),
      h('div.small.muted', { style: 'padding:0 16px 10px' }, updating || (about && `Covers ${about.firstDay} to ${about.lastDay}, ${about.trips.toLocaleString('en')} different trips.`
        + (info?.published ? ` Published ${new Date(info.published).toLocaleString('en-GB', { day: 'numeric', month: 'short', hour: 'numeric', minute: '2-digit' })}.` : '')
        + ' A new one comes by itself when you open Derech.')),
      button('Update now', updateNow),
      section(`Derech for iPhone, version ${version}`),
      h('div.small.muted', { style: 'padding:0 16px 10px' }, 'It updates itself: a new version is ready the next time you open it.'),
      section('Where it all comes from'),
      h('div.small.muted', { style: 'padding:0 16px 8px;white-space:pre-line' }, SOURCES),
      h('a.button', { href: 'https://www.openstreetmap.org/fixthemap', target: '_blank', rel: 'noopener', style: 'text-decoration:none' }, 'A path missing or wrong? Tell OpenStreetMap'));
    view.list.scrollTop = scroll;
  }

  open({ element: view.element });
  draw();
  ask('about').then(answer => { about = answer; draw(); });
}

const SOURCES = `Timetable and prices: Israel's Ministry of Transport, published nightly.

Prices are worked out from the straight line between your stops, with a free change within 90 minutes between short rides. “About” means your ride is close to the next price. Day passes aren't counted.

Buses' positions: the Ministry's live feed, passed on each minute by the Public Knowledge Workshop's Open Bus project.

Arrival times at a stop: the Ministry's own predictions, through curlbus.app. It doesn't always answer, and without it trains show timetable times only.

● Live means a bus or train is reporting right now. ○ Timetable only means nothing is, so go by it with care. A bus that should be on the road and isn't reporting gets a warning, with how many of its company's buses are reporting, so you can judge it. Not reporting is not the same as cancelled.

Chances of missing a change are the app's own estimate, from live times, usual delays and the length of the ride. Jerusalem's light rail, the Carmelit and Haifa's cable car don't report live at all.

Footpaths between stops: FOSSGIS's routing server, on OpenStreetMap data. Other walks are estimated: the straight line plus 30%, at your walking pace.

Addresses: Photon by komoot, on OpenStreetMap data. What you type for an address is sent there, with roughly where you are.

Map © OpenStreetMap contributors.

Routes are worked out on your phone. No ads, no account, and nothing about you is collected.`;
