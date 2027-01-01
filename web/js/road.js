// On a bus already, in someone's car, or hitchhiking.
import { h, replace, stop, badge, chips, button, section, segments, page, open, input, icon, openSheet, share, closeSheet, back } from './ui.js';
import { ask, now, freshPositions, freshWalks, measureWalks, inTime } from './core.js';
import { still } from './motion.js';
import * as location from './location.js';
import { placeFinder, choosePlace, placeName, pointOf } from './places.js';
import { pickTime } from './time.js';
import { openTrip } from './trip.js';
import { startRide } from './ride.js';

/**
 * "I'm on a bus": which one, then where to.
 *
 * @param onpick only asks which bus it is, and calls this with the answer
 */
export function openAboard(goal, onpick) {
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
      !onpick && (run || to) && field('Get me to', to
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

  async function pick(one) {
    if (onpick) {
      const bus = await ask('pickBus', { index: one.index });
      return back(() => onpick(bus));
    }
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

// Stopping at the side of the road takes a moment even if it's on the way.
const DETOUR_SECONDS = [55, 300, 600, 1200];
// When the driver sets off.
const TO_MEET_ME = 0;
const AT_A_TIME = 2;

// What was said about the driver, for as long as the trip stays the same.
let driver = {};

/**
 * "I'm getting a ride": the best places to get into someone's car and out of it.
 *
 * @param options.when null means now
 * @param options.isNewDriver whether this is someone else than the last time
 * @param options.bus the bus that the user is on, if the ride comes after it
 */
export function openLift({ from, to, ends, when, arriveBy, isNewDriver, bus = null }) {
  const trip = [from, to].map(place => `${place.name} ${place.lat} ${place.lon}`).join();
  if (isNewDriver || driver.trip !== trip) driver = { trip, detour: driver.detour ?? 1, setsOff: TO_MEET_ME };
  if (driver.time?.at < now()) Object.assign(driver, { setsOff: TO_MEET_ME, time: null });
  let time = when;
  let answer = null;
  let tremps = null;
  let turn = 0;
  const view = page('Getting a ride');
  const isJoining = () => bus || driver.joinsLater;
  const isReady = () => driver.goal && (driver.start || !isJoining());

  const askPlace = which => choosePlace(which === 'goal' ? 'Where is the driver going?' : 'Where does the driver start?', place => {
    driver[which] = place;
    search();
    askMissing();
  });
  const askMissing = () => {
    if (!driver.goal) askPlace('goal');
    else if (isJoining() && !driver.start) askPlace('start');
  };
  const placeField = (label, which) => h('button.block', { onclick: () => askPlace(which) }, h('div.small.muted', null, label),
    h('div.one.medium', { style: 'font-size:17px', class: driver[which] ? '' : 'muted' }, driver[which] ? h('bdi', null, placeName(driver[which])) : 'Choose a place'));

  function draw() {
    const joinsLater = isJoining();
    const hasOwnTime = bus || joinsLater && driver.setsOff !== TO_MEET_ME;
    const earliest = hasOwnTime && !bus && !arriveBy && time?.at > now() && time.name;
    replace(view.list,
      !isReady() && h('div.pad', null, joinsLater
        ? 'Say where the driver starts and ends, to see where to get in and out.'
        : 'Say where the driver is going, to see the best place to get out.'),
      h('div.pad.small.muted', null, 'From ', bus ? "the bus you're on" : h('bdi', null, placeName(from)), earliest && ` (${earliest} or later)`, ' to ', h('bdi', null, to.name)),
      bus ? h('div.block', { style: 'padding:4px 0 4px 14px' }, h('div.row', null, badge(bus.badge, 18), h('div.grow.one.medium', { style: 'font-size:17px' }, 'to ', h('bdi', null, bus.to)), icon('✕', "I'm not on this bus", () => takeBus(null))))
        : segments(['I start with them', 'I get on later'], joinsLater ? 1 : 0, choice => {
          driver.joinsLater = choice === 1;
          search();
          askMissing();
        }),
      !bus && from.here && button("I'm on a bus now", () => openAboard(null, takeBus)),
      h('div', { style: 'height:6px' }),
      joinsLater && placeField('The driver starts from', 'start'),
      placeField('The driver is going to', 'goal'),
      joinsLater && [
        h('div.pad.small.muted', { style: 'padding-bottom:6px' }, 'When does the driver set off?'),
        segments(['To meet me', 'Now', 'At a time'], driver.setsOff, choice => {
          const set = at => { driver.setsOff = choice; driver.time = at; search(); };
          if (choice === AT_A_TIME) pickTime('The driver sets off', driver.time?.at || now() + 1800, set);
          else set(null);
        }),
        driver.time && chosenTime(driver.time),
      ],
      h('div', { style: 'height:6px' }),
      !hasOwnTime && segments(['Leave now', 'Leave at', 'Arrive by'], !time ? 0 : arriveBy ? 2 : 1, choice => {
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
      !hasOwnTime && time && chosenTime(time),
      h('div.pad.small.muted', { style: 'padding-bottom:6px' }, 'How far out of their way may they go?'),
      segments(['Not at all', '5 min', '10 min', '20 min'], driver.detour, choice => { driver.detour = choice; search(); }),
      isReady() && !answer && h('div.pad', null, joinsLater ? 'Working out the best places to get in and out…' : 'Working out the best place to get out…'),
      answer?.message && h('div.pad', null, answer.message),
      answer?.lifts && [
        h('div.pad.small.muted', { style: 'padding-bottom:0' }, answer.alone),
        h('div.divided', null, answer.lifts.map((lift, i) => [
          h('button.item', { onclick: () => openTrip(lift.trip) }, answer.isJoining ? joining(lift, i) : together(lift, i)),
          !i && trempRows('On the way to the driver:', tremps?.before),
          !i && trempRows('After the ride:', tremps?.after),
        ])),
        h('div.pad.small.muted', null, answer.isJoining
          ? `Driving times are estimates without traffic. Agree on the place with the driver${answer.isMeeting ? '. The car may come a few minutes after you.' : ', and be there 5 to 15 min early.'}`
          : "Driving times don't include traffic, so 5 to 15 min are added before the bus."),
      ]);
  }

  const chosenTime = ({ name }) => h('div.pad.accent.medium', { style: 'text-align:center;padding-bottom:0' }, name);
  const summary = (lift, isBest) => [
    h('div.row', null, h('div.bold.grow', { style: `font-size:${isBest ? 30 : 22}px` }, lift.title), lift.price && h('span.price', null, lift.price)),
    lift.gain && h('div.medium', { class: lift.isSooner ? 'live' : lift.isLater && answer.isJoining ? 'warn' : 'muted' }, lift.gain),
  ];
  const place = (words, at) => h('div.accent.medium', { style: 'font-size:18px' }, words, stop(at, true), ', ', h('bdi', null, at.city));
  const getOut = (lift, words) => lift.after ? place(words, lift.after.stop)
    : h('div.accent.medium', { style: 'font-size:18px' }, 'Stay in the car to ', h('bdi', null, to.name));
  const firstRide = part => part?.first && [
    h('div.small.muted', { style: 'margin-top:6px' }, part.first),
    h('div.small', { class: part.live ? 'live' : 'muted' }, part.live ? '● live' : '○ timetable only'),
  ];
  const trempRows = (words, offers) => offers?.length > 0 && h('div', { style: 'padding-bottom:10px' },
    h('div.pad.small.muted', { style: 'padding:10px 16px 0' }, words),
    offers.map(offer => h('button.block', { onclick: () => openTremp(offer) },
      h('div.medium.accent', null, offer.title), h('div.small', null, offer.text))));

  function together(lift, i) {
    return [
      summary(lift, !i),
      h('div', { style: 'margin-top:6px' }, lift.isWorthIt
        ? getOut(lift, i ? 'Or get out at ' : 'Get out at ')
        : h('div.accent.medium', { style: 'font-size:18px' }, 'Skip the ride: the bus from near the start is as good')),
      h('div.small.muted', null, lift.inTheCar),
      lift.after && h('div', { style: 'margin-top:8px' }, chips(lift.after.chips)),
      firstRide(lift.after),
    ];
  }

  function joining(lift, i) {
    const { before, after } = lift;
    return [
      summary(lift, !i),
      h('div', { style: 'margin-top:8px' }, chips(lift.chips)),
      h('div', { style: 'margin-top:12px' },
        before ? place(i ? 'Or get in at ' : 'Get in at ', before.stop)
          : h('div.accent.medium', { style: 'font-size:18px' }, from.here ? 'Get in where you are' : ['Get in at ', h('bdi', null, from.name)]),
        before?.getOff && h('div', null, before.getOff),
        before?.nextBus && h('div.small.muted', null, before.nextBus),
        meetingTimes(lift),
        !bus && firstRide(before)),
      h('div', { style: 'margin-top:12px' }, getOut(lift, 'Get out at '), h('div.small.muted', null, lift.inTheCar), firstRide(after)),
    ];
  }

  function meetingTimes(lift) {
    const { before } = lift;
    if (answer.isMeeting) {
      return [
        !bus && h('div', null, `Leave ${lift.leaveAt}`, before && `, you're there ${before.meetAt}`),
        h('div.medium', null, `The driver sets off ${lift.driverLeaves}`),
        lift.isCarLater && h('div.small.muted', null, `The car is there around ${lift.carAt}`),
      ];
    }
    if (bus) return h('div.medium', null, `Be there by ${before.meetBy}, the car should pass around ${lift.carAt}`);
    if (!before) return h('div.small.muted', null, `The car should be there around ${lift.carAt}`);
    return [
      h('div', null, `Leave ${lift.leaveAt}, be there by ${before.meetBy}`),
      h('div.small.muted', null, `The car should pass around ${lift.carAt}`),
    ];
  }

  function takeBus(other) {
    bus = other;
    search();
    askMissing();
  }

  /** The phone may be somewhere else than where the trip starts. */
  const pointFor = async place => (place.here && from.here ? ends.slice(0, 2) : await pointOf(place));

  async function search() {
    const mine = ++turn;
    answer = tremps = null;
    draw();
    if (!isReady()) return;
    const isLater = isJoining();
    const [driverGoal, driverStart] = [await pointFor(driver.goal), isLater ? await pointFor(driver.start) : null];
    const start = bus ? bus.from : ends.slice(0, 2);
    const goal = ends.slice(2);
    const places = bus ? [goal] : [start, goal];
    const measured = measureWalks(places);
    const [isInTime] = await Promise.all([inTime(measured), freshPositions()]);
    if (mine !== turn) return;
    if (!driverGoal || isLater && !driverStart) {
      answer = { message: "Couldn't find where you are. Choose a place instead." };
      return draw();
    }
    const wanted = {
      from: start, to: goal, driverStart, driverGoal, when: time?.at || now(), arriveBy, bus: bus?.bus,
      driverLeaves: driver.setsOff === TO_MEET_ME || !isLater ? 0 : driver.time?.at || now(),
      detour: DETOUR_SECONDS[driver.detour], name: to.name, startName: from.here ? undefined : from.name,
    };
    // Real walks can bring up other places to meet, and those have walks of their own.
    let hasLateWalks = !isInTime;
    let hasWaited = false;
    for (let round = 0; round <= 3; round++) {
      const found = await ask('lift', wanted);
      await still();
      if (mine !== turn) return;
      answer = found;
      draw();
      if (!found.lifts) return;
      const offers = await ask('liftTremps');
      await still();
      if (mine !== turn) return;
      tremps = offers;
      draw();
      if (round === 3) return;
      const isLate = hasLateWalks && await measured;
      hasLateWalks = false;
      if (!isLate && !found.walks.length) return;
      let isMeasured = await freshWalks(found.walks) || isLate;
      if (!isMeasured && !hasWaited) {
        // After a failure the walking server is left alone for 20 seconds, and this page isn't refreshed.
        hasWaited = true;
        await new Promise(done => setTimeout(done, 25000));
        if (mine !== turn || !view.element.isConnected) return;
        isMeasured = [await measureWalks(places), await freshWalks(found.walks)].includes(true);
      }
      if (!isMeasured || mine !== turn) return;
    }
  }

  search();
  open({ element: view.element });
  askMissing();
}

/** Everything about one place to hitchhike from. */
export function openTremp(offer) {
  openSheet(offer.title,
    offer.facts.map(({ label, text }) => h('div', { style: 'padding:6px 16px' }, h('div.small.muted', null, label), h('div', null, text))),
    offer.way && button('How to get there', () => closeSheet(() => openTrip(offer.way)), true),
    button('Tell a friend where I am', () => share(offer.share)));
}
