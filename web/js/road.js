// On a bus already, in someone's car, or hitchhiking.
import { h, replace, stop, badge, chips, button, section, segments, page, open, input, icon, openSheet, share, closeSheet, back } from './ui.js';
import { ask, now, freshPositions, measureWalks, inTime } from './core.js';
import * as location from './location.js';
import { placeFinder, choosePlace, placeName, pointOf } from './places.js';
import { pickTime } from './time.js';
import { openTrip } from './trip.js';
import { startRide } from './ride.js';

/** "I'm on a bus": which one, then where to. */
export function openAboard(goal) {
  let to = goal;
  let run = null;
  let runs = null;
  let message = '';
  let turn = 0;
  const unfolded = new Set();
  const view = page("I'm on a bus");
  const fields = h('div');
  view.element.insertBefore(fields, view.list);
  const line = input('Line number', () => load(), { inputMode: 'search' });
  const finder = placeFinder({ hint: 'Where to?', onpick: choose, header: button('Choose on the map', () => choosePlace('Get me to', choose, { map: true })) });

  const field = (label, content) => h('div.field', null, h('label', null, label), content);
  const chosen = (content, label, onclear) => h('div.row', null, h('div.grow.one.medium', { style: 'font-size:18px' }, content), icon('✕', label, onclear));

  function draw() {
    replace(fields,
      field("I'm on bus", run
        ? chosen([badge(run.badge, 18), '  to ', h('bdi', null, run.to)], 'Another bus', () => { run = null; message = ''; draw(); load(); })
        : line),
      (run || to) && field('Get me to', to
        ? chosen(h('bdi', null, to.name), 'Another place', () => { to = null; message = ''; draw(); })
        : finder.field));
    replace(view.list,
      message && h('div.pad.warn.medium', null, message),
      run && !to ? finder.list : !run && drawRuns());
  }

  function drawRuns() {
    if (!runs) {
      return h('div.pad', null, location.isDenied() ? 'Type the number of the bus.' : 'Finding the buses where you are… Or type the number.');
    }
    if (runs.message) return h('div.pad', null, runs.message);
    return [section(runs.title), h('div.divided', null, runs.groups.map((group, i) => {
      const heading = h('div.row', null, badge(group[0].badge, 20), h('div.one.medium.grow', { style: 'font-size:18px' }, 'to ', h('bdi', null, group[0].to)));
      if (group.length === 1) return h('button.item', { onclick: () => pick(group[0]) }, heading, summary(group[0]));
      const shown = unfolded.has(i) ? group.slice(0, 20) : group.slice(0, 3);
      return h('div', null, h('div', { style: 'padding:12px 16px 2px' }, heading),
        shown.map(one => h('button.item', { style: 'padding:7px 16px', onclick: () => pick(one) }, summary(one))),
        group.length > shown.length && !unfolded.has(i) && button(`${group.length - 3} more going this way`, () => { unfolded.add(i); draw(); }));
    }))];
  }

  const summary = one => h('div', { style: 'margin-top:5px;font-size:15px' },
    h('div.row', { style: 'gap:4px' }, 'next stop', stop(one.next)),
    h('div.small', { class: one.live ? 'live' : 'muted' }, one.status));

  function pick(one) {
    run = one;
    message = '';
    line.blur();
    if (to) return go();
    draw();
  }

  function choose(place) {
    to = place;
    message = '';
    if (run) go();
    else draw();
  }

  async function go() {
    draw();
    replace(view.list, h('div.pad.medium', { style: 'font-size:18px' }, `Finding the best way on from the ${run.badge.text}…`));
    const goal = await pointOf(to);
    if (goal) await inTime(measureWalks([goal]));
    const way = await ask('wayOn', { index: run.index, here: location.here(), to: goal, name: to.name });
    if (!way) {
      message = `No way found to ${to.name} from that bus. Try another place, or another bus.`;
      to = null;
      return draw();
    }
    back(() => startRide(way.trip, true));
  }

  async function load() {
    if (run) return;
    const mine = ++turn;
    const query = line.value.trim();
    const place = location.recent(query ? 900 : 120);
    if (!query && !place) {
      runs = null;
      return draw();
    }
    const look = async () => {
      const answer = await ask('runs', {
        query, here: place && [place.lat, place.lon], accuracy: place?.accuracy, speed: place?.speed ?? -1, bearing: place?.bearing ?? -1,
      });
      if (mine !== turn || run) return;
      runs = answer;
      draw();
    };
    await look();
    if (await freshPositions()) await look();
  }

  let end;
  draw();
  open({
    element: view.element, every: 15, refresh: load,
    shown: () => {
      end = location.follow(() => { if (!runs) load(); });
      load();
    },
    hidden: () => end(),
  });
}

const DETOURS = [0, 5, 10, 20];

/** "I'm getting a ride": the best place to get out of a car that goes somewhere else. */
export function openLift({ from, to, ends, when, arriveBy }) {
  let driver = null;
  let time = when; // null means now
  let detour = 0;
  let answer = null;
  let turn = 0;
  const view = page('Ride part of the way');
  const askDriver = () => choosePlace('Where is the driver going?', place => { driver = place; search(); });

  function draw() {
    replace(view.list,
      !driver && h('div.pad', null, "Say where the driver is going, to see the best place to get out."),
      h('div.pad.small.muted', null, 'From ', h('bdi', null, placeName(from)), ' to ', h('bdi', null, to.name)),
      h('button.block', { onclick: askDriver }, h('div.small.muted', null, 'The driver is going to'),
        h('div.one.medium', { style: 'font-size:17px', class: driver ? '' : 'muted' }, driver ? h('bdi', null, driver.name) : 'Choose a place')),
      h('div', { style: 'height:6px' }),
      segments(['Leave now', 'Leave at', 'Arrive by'], !time ? 0 : arriveBy ? 2 : 1, choice => {
        if (!choice) {
          time = null;
          arriveBy = false;
          return search();
        }
        pickTime(choice === 2 ? 'Arrive by' : 'Leave at', time?.at || now() + (choice === 2 ? 7200 : 1800), picked => {
          time = picked;
          arriveBy = choice === 2;
          search();
        });
      }),
      time && h('div.pad.accent.medium', { style: 'text-align:center;padding-bottom:0' }, time.name),
      h('div.pad.small.muted', { style: 'padding-bottom:6px' }, 'How far out of their way may they go?'),
      segments(['Not at all', '5 min', '10 min', '20 min'], detour, choice => { detour = choice; search(); }),
      driver && !answer && h('div.pad', null, 'Working out the best place to get out…'),
      answer?.message && h('div.pad', null, answer.message),
      answer?.dropOffs && [
        h('div.pad.small.muted', { style: 'padding-bottom:0' }, answer.alone),
        h('div.divided', null, answer.dropOffs.map(dropOff)),
        h('div.pad.small.muted', null, "Driving times don't include traffic, so 5 to 15 min are added before the bus."),
      ]);
  }

  function dropOff(item, i) {
    return h('button.item', { onclick: () => openTrip(item.trip) },
      h('div.row', null, h('div.bold.grow', { style: `font-size:${i ? 22 : 30}px` }, item.title), item.fare && h('span.price', null, item.fare.text)),
      item.gain && h('div.medium', { class: item.sooner ? 'live' : 'muted' }, item.gain),
      h('div.accent.medium', { style: 'font-size:18px;margin-top:6px' }, item.worthIt
        ? [i ? 'Or get out at ' : 'Get out at ', stop(item.stop, true), ', ', h('bdi', null, item.stop.city)]
        : 'Skip the ride: the bus from near the start is as good'),
      h('div.small.muted', null, item.drive),
      h('div', { style: 'margin-top:8px' }, chips(item.chips)),
      item.first && h('div.small.muted', { style: 'margin-top:6px' }, item.first),
      h('div.small', { class: item.live ? 'live' : 'muted' }, item.live ? '● live' : '○ timetable only'));
  }

  async function search() {
    const mine = ++turn;
    answer = null;
    draw();
    if (!driver) return;
    const point = driver.here ? ends.slice(0, 2) : [driver.lat, driver.lon];
    await inTime(measureWalks([ends.slice(0, 2), ends.slice(2)]));
    if (mine !== turn) return;
    const found = await ask('lift', {
      from: ends.slice(0, 2), to: ends.slice(2), driver: point, when: time?.at || now(), arriveBy, detour: DETOURS[detour], name: to.name,
    });
    if (mine !== turn) return;
    answer = found;
    draw();
  }

  draw();
  open({ element: view.element });
  if (!driver) askDriver();
}

/** Everything about one place to hitchhike from. */
export function openTremp(offer) {
  openSheet(offer.title,
    offer.facts.map(({ label, text }) => h('div', { style: 'padding:6px 16px' }, h('div.small.muted', null, label), h('div', null, text))),
    offer.way && button('How to get there', () => closeSheet(() => openTrip(offer.way)), true),
    button('Tell a friend where I am', () => share(offer.share)));
}
