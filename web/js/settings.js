// Settings, on a few pages: what people change now and then comes first, and what they set once is a tap further.
import { h, replace, button, section, segments, page, open, choose, toast } from './ui.js';
import { ask, useSettings, update, forgetDelays, forgetPlaces, walkServer, state } from './core.js';
import * as store from './store.js';
import { choosePlace } from './places.js';
import { forgetLastWay } from './route.js';
import { version, findNewVersion } from './app.js';
import { offered, aimOf, usualAim } from './aims.js';
import { RELAY } from './config.js';

const PACES = ['Slow', 'Normal', 'Fast'];
const SPEEDS = [0.95, 1.25, 1.6];
const DISCOUNTS = [
  ['Full price', 'No discount'],
  ['Half price', 'Youth, seniors and others with 50% off'],
  ['Student', 'A third off'],
  ['Bus pass', 'A monthly pass without trains, so only trains cost extra'],
  ["Don't show prices", 'For free travel, or a pass that covers everything'],
];
const WALKS = [300, 500, 1000, 1500, 2000];

/** Opens a page that is drawn again after every change. */
function openPage(title, content) {
  const view = page(title);
  const draw = () => {
    const scroll = view.list.scrollTop;
    replace(view.list, content(draw));
    view.list.scrollTop = scroll;
  };
  open({ element: view.element, shown: draw });
}

const row = (title, text, onclick) =>
  h('button.item', { onclick, style: 'min-height:60px' }, h('div', null, title), text && h('div.small.muted', null, text));

const flip = (title, text, on, onflip) =>
  h('button.item.row', { role: 'switch', 'aria-checked': String(on), style: 'min-height:60px', onclick: () => onflip(!on) },
    h('div.grow', null, h('div', null, title), text && h('div.small.muted', null, text)), h('span.switch', { class: on ? 'on' : '' }));

const pick = (title, text, values, value, name, onpick) =>
  row(title, text, () => choose(title, values.map(name), values.indexOf(value), i => onpick(values[i])));

const minutes = seconds => seconds ? `${seconds / 60} min` : 'None';

function walk(straight) {
  const metres = straight * 1.3;
  const distance = metres < 1000 ? `${Math.round(metres / 10) * 10} m` : `${(metres / 1000).toFixed(1)} km`;
  return `${distance}, ${Math.round(metres / SPEEDS[store.get('pace')] / 60)} min`;
}

function change(key, value, draw) {
  store.set(key, value);
  useSettings();
  draw();
}

export function openSettings() {
  findLastDay();
  openPage('Settings', drawSettings);
}

const drawSettings = draw => [
  pick('Usual route', usualAim().name, offered().map(aim => aim.id), usualAim().id, id => [aimOf(id).name, aimOf(id).text], id => change('aim', id, draw)),
  pick('Longest walk', walk(store.get('walk')), WALKS, store.get('walk'), walk, metres => change('walk', metres, draw)),
  flip('Use trains', null, store.get('trains'), on => change('trains', on, draw)),
  row('More settings', null, openMore),
  row('Check for a new version', `You have ${version}`, async () => {
    if (!await findNewVersion()) toast('You have the newest version');
  }),
  row('About Derech', null, openAbout),
];

let walkStatus = '';

/** When the walking server last answered, as someone may wonder why walks are only a guess. */
async function checkWalkServer() {
  const { answeredAt, restUntil, refusal } = await walkServer();
  const time = at => new Date(at).toLocaleTimeString([], { hour: 'numeric', minute: '2-digit' });
  if (restUntil > Date.now()) walkStatus = refusal ? `. It's too busy (${refusal}), so Derech waits until ${time(restUntil)}` : ". It isn't answering now";
  else walkStatus = answeredAt ? `. It last answered at ${time(answeredAt * 1000)}` : '';
}

const openMore = () => checkWalkServer().then(() => openPage('More settings', draw => {
  const pace = store.get('pace');
  const discount = store.get('discount');
  const waits = [0, 60, 120, 180, 300, 600];
  const set = key => value => change(key, value, draw);
  return [
    section('Routes'),
    pick('Walking pace', PACES[pace], [0, 1, 2], pace, i => PACES[i], set('pace')),
    pick('Spare time at each change', minutes(store.get('change')), waits, store.get('change'), minutes, set('change')),
    pick('Prices', DISCOUNTS[discount][0], [0, 1, 2, 3, 4], discount, i => DISCOUNTS[i], set('discount')),
    flip('Trempim', 'Shows where a ride would beat the bus', store.get('tremp'), set('tremp')),
    flip('Real walking paths', `Your start and destination go to a walking server${store.get('footpaths') ? walkStatus : ''}`, store.get('footpaths'), async on => {
      if (!on) await forgetPlaces();
      change('footpaths', on, draw);
    }),
    section('Alerts'),
    flip('Sound', 'Works while Derech is open with the screen on', store.get('sound'), set('sound')),
    pick('Spare time at the first stop', minutes(store.get('early')), [0, 120, 300, 600], store.get('early'), minutes, set('early')),
    lastWayHome(draw),
    // Delays are learned from live times.
    RELAY && flip('Learn usual delays', 'Checks how late buses run while Derech is open', store.get('learn'), async on => {
      if (!on) await forgetDelays();
      change('learn', on, draw);
    }),
    section('Stop names'),
    segments(['English', 'עברית'], store.get('hebrew') ? 1 : 0, choice => change('hebrew', !!choice, draw)),
    section('On this phone'),
    row('Timetable', timetableText(), openTimetable),
    row('Clear recent places', null, () => { store.set('recentPlaces', []); store.set('recentBuses', []); toast('Cleared'); }),
  ];
}));

function lastWayHome(draw) {
  const home = store.get('home');
  const set = (key, value) => {
    forgetLastWay();
    change(key, value, draw);
  };
  const chooseHome = then => choosePlace('Where is home?', place => {
    const last = store.get('lastPlace');
    if (place.here && !last) return toast("The app doesn't know where you are yet");
    then?.();
    set('home', place.here ? { name: 'home', detail: '', lat: last.lat, lon: last.lon } : place);
  });
  return [
    flip('Last way home', 'Shows the last way of the day on the first screen', store.get('lastHome'), on => {
      if (on && !home) chooseHome(() => store.set('lastHome', true));
      else set('lastHome', on);
    }),
    home && row('Home', [home.name, home.detail].filter(Boolean).join(', '), () => chooseHome()),
    home && row('From', store.get('homeFrom')?.name || 'Where you last were',
      () => choosePlace('Where from?', place => set('homeFrom', place.here ? null : place))),
  ];
}

let lastDay = '';
const timetableText = () => lastDay && `Times until ${lastDay}`;
const findLastDay = () => ask('about').then(about => { lastDay = about.lastDay; });

let updating = '';

export const openTimetable = () => findLastDay().then(() => openPage('Timetable', drawTimetable));

function drawTimetable(draw) {
  async function updateNow() {
    const say = text => { updating = text; draw(); };
    state.onprogress = percent => say(`Downloading, ${percent}%`);
    say('Looking for a newer one…');
    let result;
    try {
      result = await update() ? 'The timetable is up to date' : 'You already have the newest one';
      await findLastDay();
    } catch (error) {
      result = `Couldn't update: ${error.message}`;
    }
    state.onprogress = null;
    say('');
    toast(result);
  }
  const published = state.timetable?.published;
  return [
    h('div.pad', null, updating || [timetableText(), published && `. Published ${new Date(published)
      .toLocaleString('en-GB', { day: 'numeric', month: 'short', hour: 'numeric', minute: '2-digit' })}`]),
    !updating && button('Update now (12 MB)', updateNow),
    h('div.pad.small.muted', null, 'A new one also comes by itself when you open Derech.'),
  ];
}

const ABOUT = [
  ['Live times', RELAY
    ? `● live: the bus or train is reporting now.
○ timetable: it isn't, so it may be late or not come.
Trains rarely report. Jerusalem's light rail, the Carmelit and Haifa's cable car never do.`
    : "They aren't on yet in this version. All times are from the timetable, so a bus may be late or not come."],
  ['Prices', 'For paying ride by ride. “About” means the price could be one step higher or lower.'],
  ['Estimates', `The chance of missing a bus ${RELAY ? 'comes from live times and usual delays' : 'comes from how late buses usually run'}. Walks go by the streets where those are known. A walk marked ~ is the straight line plus 30%.`],
  ['Privacy', "No ads and no account, and nothing about you is collected. Routes are worked out on your phone. Derech sends the address you type to Photon, with roughly where you are. It asks a walking server for the way on foot, OpenStreetMap for the map, and GitHub for new versions and timetables. The walking server, run by the FOSSGIS association in Germany, gets your start and destination, and where you are during a ride if you leave the planned walk. It keeps a log. Turn off Real walking paths to send it nothing."],
  ['Sources', `Timetable and prices: Israel's Ministry of Transport.${RELAY && ' Live times: the Ministry, through Open Bus.'}
Map: © OpenStreetMap contributors. Walking paths: FOSSGIS. Addresses: Photon by komoot.`],
];

const openAbout = () => openPage('About Derech', () => [
  ABOUT.map(([title, text]) => [section(title), h('div', { style: 'padding:0 16px 4px;white-space:pre-line' }, text)]),
  h('a.item', { href: 'https://www.openstreetmap.org/fixthemap', target: '_blank', rel: 'noopener', style: 'margin-top:12px;color:inherit;text-decoration:none' },
    h('div', null, 'Fix the map'), h('div.small.muted', null, 'Tell OpenStreetMap about a wrong or missing path')),
]);
