// The day and time picker.
import { h, replace, openSheet, closeSheet, button, segments } from './ui.js';
import { ask, now } from './core.js';

const ROW = 46;

/** One wheel. Turning it calls `onturn` with the row it stops at. */
function wheel(label, onturn) {
  const element = h('div.wheel', { tabindex: 0, role: 'listbox', 'aria-label': label });
  let timer;
  let names = '';
  let at = 0;
  const mark = () => [...element.children].forEach((row, i) => row.classList.toggle('on', i === at));
  element.addEventListener('scroll', () => {
    const index = Math.max(0, Math.min(element.children.length - 1, Math.round(element.scrollTop / ROW)));
    if (index !== at) {
      at = index;
      mark();
    }
    clearTimeout(timer);
    timer = setTimeout(() => {
      if (element.dataset.settled !== String(at)) {
        element.dataset.settled = at;
        onturn(at);
      }
    }, 120);
  });
  element.addEventListener('click', event => {
    const index = [...element.children].indexOf(event.target);
    if (index >= 0) element.scrollTo({ top: index * ROW, behavior: 'smooth' });
  });
  element.show = (rows, index) => {
    if (names !== rows.join()) {
      names = rows.join();
      element.replaceChildren(...rows.map(row => h('div', { role: 'option' }, row)));
    }
    at = index;
    element.dataset.settled = index;
    element.scrollTop = index * ROW;
    mark();
  };
  return element;
}

/** Answers with the time and its name, such as "Tomorrow, 8:30". */
export function pickTime(title, at, ondone) {
  let picked = null;
  const verb = title === 'Leave at' ? 'Leave' : title;
  const confirm = button('', () => closeSheet(() => ondone({ ...picked, at: Math.max(now(), picked.at) })), true);
  const until = h('div.muted', { style: 'text-align:center;font-size:15px;padding-top:6px' });
  const warning = h('div.warn.medium', { style: 'text-align:center;font-size:15px;min-height:26px;padding:2px 16px' });
  const turn = async change => {
    picked = await ask('time', change);
    days.show(picked.days, picked.day);
    hours.show(picked.hours, picked.hour);
    minutes.show(picked.minutes, picked.minute);
    confirm.textContent = `${verb} ${picked.when}`;
    until.textContent = picked.in;
    warning.textContent = picked.warning || '';
  };
  const days = wheel('Day', day => turn({ day }));
  const hours = wheel('Hour', hour => turn({ hour }));
  const minutes = wheel('Minute', minute => turn({ minute }));
  openSheet(title, h('div.wheels', null, days, hours, minutes), until, warning, confirm);
  turn({ at });
}

/**
 * Asks for the times to leave between on one day or several, or any time then.
 *
 * @param wanted where to start: a time, the weekdays for several days, and the hours and days if they are known
 */
export function pickRange(wanted, ondone) {
  let picked = null;
  const pick = which => () => { if (picked) closeSheet(() => ondone(picked[which])); };
  const anyTime = button('', pick('anyTime'));
  const turn = async change => {
    picked = await ask('range', change);
    draw();
  };
  const days = wheel('Day', pickDay => turn({ pickDay }));
  const starts = wheel('From', pickFrom => turn({ pickFrom }));
  const ends = wheel('To', pickTo => turn({ pickTo }));
  const names = ['', 'from', 'to'].map(name => h('div', null, name));
  const howMany = h('div');
  const week = h('div.week');
  const draw = () => {
    const several = picked.isSeveralDays;
    // With one day left in the timetable there is nothing to choose.
    replace(howMany, picked.week.length > 1 && segments(['One day', 'Several days'], several ? 1 : 0, choice => turn({ isSeveralDays: choice === 1 })));
    replace(week, several && picked.week.map(({ name, date, isPicked }, togglePicked) =>
      h('button.medium', { class: isPicked ? 'on' : '', 'aria-pressed': String(isPicked), onclick: () => turn({ togglePicked }) }, name, h('br'), date)));
    days.hidden = names[0].hidden = several;
    days.show(picked.days, picked.day);
    starts.show(picked.starts, picked.start);
    ends.show(picked.ends, picked.end);
    anyTime.textContent = picked.anyTimeName;
  };
  openSheet('Best time to leave', howMany, week,
    h('div.wheel-names.range', null, names),
    h('div.wheels.range', null, days, starts, ends), h('div', { style: 'height:12px' }),
    button('Find the best time', pick('range'), true), anyTime);
  turn(wanted);
}
