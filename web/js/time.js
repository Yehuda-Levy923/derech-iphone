// The day and time picker.
import { h, openSheet, closeSheet, button } from './ui.js';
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
