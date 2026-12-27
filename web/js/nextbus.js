// "Next bus": a line and a stop, and when it comes.
import { h, replace, stop, badge, button, icon, section, input, page, open } from './ui.js';
import { ask, askLive } from './core.js';
import * as store from './store.js';
import * as location from './location.js';
import { boardRow } from './places.js';
import { openMap } from './maps.js';
import { openRun, openLine } from './browse.js';

/** Choosing a line and a stop, in either order. */
export function openNextBus() {
  let line = null;
  let at = null;
  let way = 0;
  let turn = 0;
  const view = page('Next bus');
  const fields = h('div');
  view.element.insertBefore(fields, view.list);
  const lineField = input('Line number', () => load());
  const stopField = input('Stop name or code', () => load());
  let onStop = false;
  lineField.addEventListener('focus', () => { onStop = false; load(); });
  stopField.addEventListener('focus', () => { onStop = true; load(); });

  function draw() {
    const field = (label, content) => h('div.field', null, h('label', null, label), content);
    const chosen = (content, label, onclear) => h('div.row', null, h('div.grow.one.medium', { style: 'font-size:18px' }, content), icon('✕', label, onclear));
    replace(fields,
      field('Bus', line ? chosen([badge(line.badge, 18), '  ', h('bdi', null, line.ends)], 'Another line', () => { line = null; onStop = false; draw(); load(); }) : lineField),
      field('At', at ? chosen(stop(at), 'Another stop', () => { at = null; onStop = true; draw(); load(); }) : stopField));
  }

  function chooseLine(item) {
    line = item;
    lineField.value = '';
    if (at) return done();
    way = 0;
    onStop = true;
    draw();
    load();
  }

  function chooseStop(item) {
    at = item;
    stopField.value = '';
    if (line) return done();
    onStop = false;
    draw();
    load();
  }

  function done() {
    openNextTimes({ key: line.key, stop: at.i, way: at.way ?? -1 });
    line = at = null;
    onStop = false;
    draw();
  }

  const openBoard = board => openNextTimes({ id: board.id });
  const stopRow = item => h('button.item.row', { onclick: () => chooseStop(item) },
    h('div.grow', null, stop(item), item.subtitle && h('div.one.small.muted', null, h('bdi', null, item.subtitle))),
    item.distance && h('span.small.muted', null, item.distance));

  async function load() {
    const mine = ++turn;
    const current = () => mine === turn;
    const here = location.here();
    if (!onStop && !line) {
      return askLive('busLines', () => ({
        query: lineField.value.trim(), stop: at ? at.i : -1, here, kept: store.get('starredBuses'), recent: store.get('recentBuses'),
      }), answer => replace(view.list,
        answer.boards.length > 0 && !lineField.value && section('Starred'),
        h('div.divided', null, answer.boards.map(board => boardRow(board, () => openBoard(board)))),
        answer.recent.length > 0 && section('Recent'),
        h('div.divided', null, answer.recent.map(board => boardRow(board, () => openBoard(board)))),
        answer.matches.length > 0 && !lineField.value && section(at ? 'Lines at this stop' : 'Near you'),
        h('div.divided', null, answer.matches.map(item => h('button.item.row', { onclick: () => chooseLine(item) },
          badge(item.badge, 18), h('div.grow', null, h('div.one', null, h('bdi', null, item.ends)), h('div.one.small.muted', null, h('bdi', null, item.operator)))))),
        !answer.boards.length && !answer.recent.length && !answer.matches.length && h('div.pad.muted', null, lineField.value ? 'No line by that number' : 'Type the number of the bus.')), current);
    }
    const query = stopField.value.trim();
    const answer = line ? await ask('lineStops', { key: line.key, query, way, here }) : await ask('busStops', { query, here });
    if (!current() || !answer) return;
    replace(view.list,
      answer.ways?.length > 1 && h('div.divided', null, answer.ways.map((name, i) =>
        h('button.item', { class: i === answer.way ? 'accent bold' : 'medium', onclick: () => { way = i; load(); } }, i === answer.way ? '■  ' : '□  ', name))),
      answer.near?.length > 0 && [section('Nearest to you'), h('div.divided', null, answer.near.map(stopRow)), section('All its stops')],
      h('div.divided', null, answer.stops.map(stopRow)),
      !answer.stops.length && h('div.pad.muted', null, query ? 'No stop by that name' : 'Type the name or code of the stop.'));
  }

  let end;
  draw();
  open({
    element: view.element, every: 20, refresh: () => { if (!onStop) load(); },
    shown: () => {
      let found = !!location.here();
      end = location.follow(place => {
        if (!found && place) load();
        found ||= !!place;
      });
      load();
    },
    hidden: () => end(),
  });
}

/** The next times of a line at a stop, one block for each way it goes. */
export function openNextTimes({ key = '', stop: at = -1, way = -1, id = '' }) {
  const view = page('');
  const load = () => askLive('nextTimes', () => ({ key, stop: at, way, id, here: location.here() }), draw, () => view.element.isConnected);

  function draw(answer) {
    if (!answer) return replace(view.list, h('div.pad', null, 'This bus is no longer in the timetable.'));
    if (id || at >= 0) answer.boards.slice(0, 1).forEach(board => store.remember('recentBuses', board.id));
    replace(view.heading, badge(answer.line.badge, 18), '  ', h('span.muted', { style: 'font-size:15px;font-weight:400' }, h('bdi', null, answer.line.ends)));
    replace(view.list, answer.boards.map(block),
      !answer.boards.length && h('div.pad', null, "This line doesn't stop near you."),
      button('All its times and stops', () => openLine({ key: answer.line.key })));
  }

  function block(board) {
    const kept = store.get('starredBuses').includes(board.id);
    return h('div', { style: 'padding:14px 16px;border-bottom:1px solid var(--line)' },
      h('div.row.top', null,
        h('div.grow', null, h('div.bold', { style: 'font-size:20px' }, 'to ', h('bdi', null, board.to)),
          h('div', null, stop(board.stop, true)),
          h('div.small.muted', null, h('bdi', null, board.stop.city), board.stop.platform && `, platform ${board.stop.platform}`, board.distance && `, ${board.distance}`)),
        icon('⌖', 'Map', () => openMap({ pattern: board.pattern })),
        icon(kept ? '★' : '☆', kept ? 'On the first screen. Tap to remove' : 'Keep it on the first screen', () => { store.toggle('starredBuses', board.id); load(); })),
      board.times.length
        ? [h('button', { style: 'display:block;width:100%;margin-top:12px', onclick: () => openRun(board.times[0]) },
          h('div.bold', { style: 'font-size:40px;line-height:1.1', class: board.times[0].live ? 'live' : '' }, board.times[0].in),
          h('div', { class: board.times[0].live ? 'live' : board.times[0].doubtful ? 'warn' : 'muted' }, board.times[0].status, board.times[0].doubtful && ', may not come')),
        board.times.length > 1 && h('div.times', null, board.times.slice(1).map(time => h('button', { onclick: () => openRun(time) },
          h('div.in', { class: time.live ? 'live' : '' }, time.in), h('div', { style: 'font-size:13px', class: time.live ? 'live' : 'muted' }, time.status))))]
        : h('div.muted', { style: 'margin-top:12px' }, 'None in the coming hours'));
  }

  load();
  return open({ element: view.element, refresh: load });
}
