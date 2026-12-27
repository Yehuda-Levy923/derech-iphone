// Lines and stops: the second tab, and the screens of one stop, one line and one bus.
import { h, replace, stop, badge, button, icon, section, segments, input, page, open, mark } from './ui.js';
import { ask, askLive } from './core.js';
import * as store from './store.js';
import * as location from './location.js';
import { boardRow, stopPlace } from './places.js';
import { searchFor } from './app.js';
import { openMap } from './maps.js';
import { openNextTimes } from './nextbus.js';

export const element = h('div.fill', { style: 'display:flex;flex-direction:column', hidden: true });

let kind = 0; // 0 lines, 1 stops
let field = null;
let list = null;
let following = null;
let turn = 0;

export function shown() {
  following ||= location.follow(() => { if (!field.value) load(); });
  if (!field) draw();
  load();
}

export function hidden() {
  following?.();
  following = null;
}

export const refresh = () => load();

function draw() {
  const before = field?.value || '';
  field = input(kind ? 'Stop name or code' : 'Line number or place', () => { list.scrollTop = 0; load(); }, { value: before });
  list = h('div.list');
  replace(element,
    h('div', { style: 'height:10px' }),
    segments(['Lines', 'Stops'], kind, choice => { kind = choice; draw(); load(); }),
    h('div.search', null, field), list);
}

function load() {
  const mine = ++turn;
  const query = field.value.trim();
  const asked = kind;
  askLive(kind ? 'stops' : 'lines', () => ({
    query, here: location.here(), stars: store.get(asked ? 'starredStops' : 'starredLines'),
  }), answer => {
    const none = !answer.boards.length && !answer.matches.length && !answer.nearby.length;
    replace(list,
      h('div.divided', null, answer.boards.map(board => boardRow(board, () => openNextTimes({ id: board.id })))),
      !query && answer.matches.length > 0 && section('Starred'),
      h('div.divided', null, answer.matches.map(nextRow)),
      answer.nearby.length > 0 && section('Near you'),
      h('div.divided', null, answer.nearby.map(nextRow)),
      none && h('div.pad.muted', null, query ? `No ${asked ? 'stop' : 'line'} by that name`
        : location.isDenied() ? 'Type to search. With location on, the nearest ones show here.' : 'Type to search. The nearest ones show here once your location is found.'),
      answer.other > 0 && query && button(asked ? `${answer.other} lines match too` : `${answer.other} stops match too`, () => { kind = asked ? 0 : 1; draw(); load(); }));
  }, () => mine === turn);
}

/** A line or a stop with its next departures. */
function nextRow(item) {
  const isStop = !!item.stop;
  return h('button.item', { onclick: () => isStop ? openStop(item.stop) : openLine({ key: item.key }) },
    h('div.row', null, !isStop && badge(item.badge, 18),
      h('div.grow', null,
        h('div.medium', { class: isStop ? '' : 'one' }, isStop ? stop(item.stop, true) : h('bdi', null, item.title)),
        (item.subtitle || item.operator) && h('div.one.small.muted', null, h('bdi', null, item.subtitle || item.operator))),
      item.distance && h('span.small.muted', null, item.distance)),
    item.departures.length
      ? item.departures.map(departure => h('div.row.small', { style: 'margin-top:5px' },
        isStop && badge(departure.badge, 13),
        h('span.medium', { style: 'min-width:62px', class: departure.live ? 'live' : '' }, (departure.live ? '● ' : '○ ') + departure.in),
        h('span.grow.one', null, 'to ', h('bdi', null, departure.to), !isStop && [', ', h('bdi', null, departure.stop.name)]),
        !isStop && departure.distance && h('span.muted', null, departure.distance)))
      : h('div.small.muted', { style: 'margin-top:5px' }, isStop ? 'Nothing leaves here soon' : 'None soon'));
}

const starButton = (key, value) => {
  const has = () => store.get(key).includes(value);
  const label = () => has() ? 'Starred. Tap to remove' : 'Keep it at the top';
  const element = icon(has() ? '★' : '☆', label(), () => {
    store.toggle(key, value);
    element.textContent = has() ? '★' : '☆';
    element.setAttribute('aria-label', label());
  });
  return element;
};

/** The departure board of a stop. */
export function openStop(from) {
  let day = 0; // 0 means what's coming up
  let most = 40;
  let toNext = false; // scroll to the next departure of the day
  const only = new Set();
  const view = page('', starButton('starredStops', String(from.code)));
  replace(view.heading, h('bdi', null, from.name));
  const load = () => askLive('stop', () => ({ stop: from.i, day, lines: [...only], max: most, here: location.here() }), draw, () => view.element.isConnected);

  function draw({ stop: at, hebrewName, distance, lines, days, rows, count }) {
    const scroll = view.list.scrollTop;
    replace(view.list,
      h('div.pad', null,
        h('div.bold', { style: 'font-size:20px' }, `Stop ${at.code}`, at.platform && `, platform ${at.platform}`),
        hebrewName && hebrewName !== at.name && h('div', null, h('bdi', null, hebrewName)),
        h('div.small.muted', null, h('bdi', null, at.city), distance && `, ${distance}`)),
      h('div.pair', null, button('Map', () => openMap({ stop: at })),
        button('Go here', () => searchFor(stopPlace(at)))),
      lines.length > 1 && h('div', { style: 'display:flex;gap:6px;overflow-x:auto;padding:8px 16px' }, lines.map(line =>
        h('button.medium', {
          style: `flex:none;min-height:42px;padding:4px 14px;background:var(${only.has(line.id) ? '--accent' : '--surface'});color:var(${only.has(line.id) ? '--on-accent' : '--ink'})`,
          'aria-pressed': String(only.has(line.id)),
          onclick: () => { only.has(line.id) ? only.delete(line.id) : only.add(line.id); load(); },
        }, h('bdi', null, line.name)))),
      h('div', { style: 'height:6px' }),
      segments(['Coming up', 'Whole day'], day ? 1 : 0, choice => {
        if (choice) return wholeDay(0);
        day = 0;
        most = 40;
        load();
      }),
      days && dayBar(days, wholeDay),
      h('div.divided', null, rows.map(row => days ? dayRow(row) : soonRow(row))),
      !rows.length && h('div.pad.muted', null, days ? 'Nothing leaves here that day' : 'Nothing leaves here in the coming hours'),
      count > rows.length && button('More', () => { most += 80; load(); }));
    view.list.scrollTop = scroll;
    if (toNext) [...view.list.querySelectorAll('.passed')].pop()?.scrollIntoView({ block: 'start' });
    toNext = false;
  }

  async function wholeDay(next) {
    if (!next) {
      next = (await ask('about')).today;
      toNext = true;
    }
    day = next;
    most = 400;
    load();
  }

  load();
  return open({ element: view.element, refresh: () => { if (!day) load(); } });
}

function dayBar({ name, before, after }, onpick) {
  const arrow = (glyph, label, to) => {
    const element = icon(glyph, label, () => onpick(to));
    element.disabled = !to;
    return element;
  };
  return h('div.row', { style: 'padding:4px 8px' }, arrow('‹', 'The day before', before),
    h('div.grow.medium', { style: 'text-align:center' }, name), arrow('›', 'The day after', after));
}

const soonRow = row => h('button.item.row', { onclick: () => openRun(row) },
  badge(row.badge, 18),
  h('div.grow', null, h('div.one.medium', null, 'to ', h('bdi', null, row.to)),
    h('div.small', { class: row.live ? 'live' : 'muted' }, row.live ? '● live, ' : '○ timetable', row.detail && (row.live ? '' : ', ') + row.detail),
    row.doubt && h('div.small', { class: row.doubt.strong ? 'warn' : 'muted' }, row.doubt.text),
    row.usual && h('div.small.muted', null, row.usual)),
  h('div.bold', { style: 'font-size:20px;white-space:nowrap', class: row.live ? 'live' : '' }, row.in));

const dayRow = row => h('button.item.row', { class: row.gone ? 'passed' : '', onclick: () => openRun(row) },
  h('span.bold', { style: 'width:66px;white-space:nowrap' }, row.scheduled), badge(row.badge, 15),
  h('div.grow.one', null, 'to ', h('bdi', null, row.to)),
  row.live && !row.gone && h('span.small.live', null, `● ${row.expected}`));

/** A line: its times from one stop, its buses on the road and its stops. */
export function openLine({ key, pattern = -1, stop: at = -1 }) {
  let [way, day, from] = [0, 0, at];
  let showStops = false;
  let shownPattern = -1;
  const view = page('', icon('⌖', 'Map of the line', () => shownPattern >= 0 && openMap({ pattern: shownPattern })), starButton('starredLines', key));
  const load = () => askLive('line', () => ({ key, pattern, way, stop: from, day }), draw, () => view.element.isConnected);

  function draw(line) {
    if (!line) return replace(view.list, h('div.pad', null, 'This line is no longer in the timetable.'));
    const scroll = view.list.scrollTop;
    shownPattern = line.pattern;
    way = line.way;
    pattern = -1;
    replace(view.heading, badge(line.line.badge, 18), '  ', h('span.muted', { style: 'font-size:15px;font-weight:400' }, h('bdi', null, line.line.operator)));
    const turnTo = next => { way = next; from = -1; load(); };
    replace(view.list,
      h('div', { style: 'height:10px' }),
      line.ways.length === 2 ? segments(line.ways, line.way, turnTo)
        : line.ways.length > 2 ? h('div.divided', null, line.ways.map((name, i) => h('button.item', { class: i === line.way ? 'accent bold' : '', onclick: () => turnTo(i) }, name)))
          : h('div.pad.medium', null, line.ways[0]),
      dayBar(line.days, next => { day = next; load(); }),
      h('button.block', { onclick: () => { showStops = !showStops; draw(line); } },
        h('div.small.muted', null, 'Times from'), h('div.medium', null, stop(line.from, true), '  ▾')),
      showStops && h('div.divided', null, line.stops.map(item => h('button.item', { onclick: () => { from = item.i; showStops = false; load(); } }, stop(item)))),
      h('div.hours', null, line.hours.map(({ hour, times }) => [h('div.hour', null, hour),
        h('div', null, times.map(time => h('button', { class: time.next ? 'next' : time.gone ? 'gone' : '', onclick: () => openRun(time) },
          time.live && h('span.live', null, '●'), time.time, time.expected && h('span.live', null, time.expected))))])),
      h('div.pad.small.muted', null, line.note || 'No departures on this day.'),
      section(line.road),
      h('div.divided', null, line.buses.map(bus => h('button.item', { onclick: () => openRun(bus) },
        h('div', null, bus.before, stop(bus.stop)), h('div.small.live', null, `● ${bus.text}`)))),
      section('Stops'),
      h('div.divided', null, line.stops.map(item => h('button.item', { onclick: () => openStop(item) }, stop(item)))));
    view.list.scrollTop = scroll;
  }

  load();
  return open({ element: view.element, refresh: load });
}

/** One bus on its way, stop by stop. */
export function openRun({ line, trip, day, at }) {
  let scrolled = false;
  const view = page('');
  const load = () => askLive('run', () => ({ line, trip, day, position: at }), draw, () => view.element.isConnected);

  function draw(run) {
    replace(view.heading, badge(run.badge, 18), '  to ', h('bdi', null, run.to));
    let mine = null;
    const scroll = view.list.scrollTop;
    replace(view.list,
      h('div.pad', null,
        h('div', null, 'Sets out from ', stop(run.from, true), ` at ${run.starts}`),
        h('div', { style: 'margin-top:6px' }, mark(run.live), '  ', h('span', { class: run.live ? 'live' : 'muted' }, run.status)),
        run.doubt && h('div.small', { class: run.doubt.strong ? 'warn' : 'muted' }, run.doubt.text),
        run.usual && h('div.small.muted', null, run.usual)),
      h('div.pair', null, button('Map', () => openMap({ pattern: run.pattern, trip, day })), button('All its times', () => openLine({ key: run.key, pattern: run.pattern }))),
      h('div', { style: 'padding-top:8px' }, run.stops.map((item, i) => {
        const row = h('button.leg', { style: 'width:100%', class: item.past ? 'passed' : '', onclick: () => openStop(item.stop) },
          h('div.at', { style: 'font-size:16px', class: item.live ? 'live' : '' }, item.live && item.time !== item.scheduled && h('span.was', null, item.scheduled), item.time),
          h('div.what', { style: `padding:12px 0 12px 14px;border-color:${run.badge.color}` },
            h('div', { class: i === at ? 'bold' : '' }, stop(item.stop, true)),
            item.here && h('div.small.live.medium', null, `● ${item.here}`), item.note && h('div.small.warn', null, item.note)));
        if (i === at) mine = row;
        return row;
      })));
    view.list.scrollTop = scroll;
    if (!scrolled && at > 5 && mine) mine.scrollIntoView({ block: 'center' });
    scrolled = true;
  }

  load();
  return open({ element: view.element, refresh: load });
}
