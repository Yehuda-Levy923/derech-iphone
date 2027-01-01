// Pieces that screens are built from, and moving between screens.

export function h(tag, props, ...children) {
  const [name, ...classes] = tag.split('.');
  const element = document.createElement(name || 'div');
  if (classes.length) element.className = classes.join(' ');
  for (const [key, value] of Object.entries(props || {})) {
    if (value === undefined || value === null || value === false) continue;
    if (key.startsWith('on')) element.addEventListener(key.slice(2), value);
    else if (key === 'class') element.className += ' ' + value;
    else if (key === 'style') element.style.cssText = value;
    else if (key in element && key !== 'list') element[key] = value;
    else element.setAttribute(key, value === true ? '' : value);
  }
  add(element, children);
  return element;
}

export function add(element, children) {
  for (const child of [children].flat(5)) {
    if (child === undefined || child === null || child === false || child === '') continue;
    element.append(child instanceof Node ? child : dimCodes(String(child)));
  }
  return element;
}

export function replace(element, ...children) {
  element.textContent = '';
  return add(element, children);
}

/** Stop codes in a sentence are smaller and grey. */
function dimCodes(text) {
  const parts = text.split(/(\u00a0\(\d+\))/);
  if (parts.length === 1) return document.createTextNode(text);
  const all = document.createDocumentFragment();
  parts.forEach((part, i) => {
    if (i % 2) all.append(h('span.code', { textContent: part }));
    else all.append(part);
  });
  return all;
}

/** A long name is cut short, but the code always shows. */
export function stop(stop, whole) {
  return h('span.stop', { class: whole ? 'whole' : '' },
    h('span', null, h('bdi', { textContent: stop.name })),
    h('span.code', { textContent: `\u00a0(${stop.code})` }));
}

export const badge = ({ text, color }, size) =>
  h('span.badge', { style: `background:${color};${size ? `font-size:${size}px` : ''}`, dir: 'auto', textContent: text });

const WALK = 'M13.5 5.5c1.1 0 2-.9 2-2s-.9-2-2-2-2 .9-2 2 .9 2 2 2zM9.8 8.9L7 23h2.1l1.8-8 2.1 2v6h2v-7.5l-2.1-2'
  + ' .6-3C14.8 12 16.8 13 19 13v-2c-1.9 0-3.5-1-4.3-2.4l-1-1.6c-.4-.6-1-1-1.7-1-.3 0-.5.1-.8.1L6 8.3V13h2V9.6l1.8-.7';

function walkIcon() {
  const icon = document.createElementNS('http://www.w3.org/2000/svg', 'svg');
  icon.setAttribute('viewBox', '0 0 24 24');
  const path = document.createElementNS('http://www.w3.org/2000/svg', 'path');
  path.setAttribute('d', WALK);
  icon.append(path);
  return icon;
}

/** The rides and walks of a trip in order. */
export function chips(list) {
  return h('div.chips', null, list.map((chip, i) => [
    i > 0 && h('span.then', { textContent: '›' }),
    chip.walk ? h('span.walk', null, walkIcon(), ' ' + chip.walk) : chip.ride ? h('span.ride', null, chip.ride) : badge(chip.badge),
  ]));
}

export const mark = (live, short) =>
  h('span.medium', { class: live ? 'live' : 'muted', textContent: live ? '● live' : short ? '○ timetable' : '○ timetable only' });

export const button = (text, onclick, main) => h('button.button', { class: main ? 'main' : '', onclick }, text);
export const icon = (glyph, label, onclick) => h('button.icon', { 'aria-label': label, onclick, textContent: glyph });
export const section = text => h('div.section', null, text);

export function segments(names, chosen, onpick) {
  return h('div.segments', null, names.map((name, i) =>
    h('button', { class: i === chosen ? 'on' : '', 'aria-pressed': String(i === chosen), onclick: () => onpick(i) }, name)));
}

/** A field that answers with what was typed, once typing pauses. */
export function input(hint, onchange, props) {
  let timer;
  const field = h('input', {
    type: 'text', placeholder: hint, 'aria-label': hint, autocomplete: 'off', autocapitalize: 'off', spellcheck: false,
    enterKeyHint: 'search', ...props,
    oninput: () => {
      clearTimeout(timer);
      timer = setTimeout(() => onchange(field.value.trim()), 130);
    },
    onkeydown: event => { if (event.key === 'Enter') field.blur(); },
  });
  field.setAttribute('autocorrect', 'off');
  return field;
}

const root = document.getElementById('app');
const stack = [];
let popping = null;

export const top = () => stack[stack.length - 1];

/**
 * Opens a screen: an object with an `element`, and optionally `shown`, `hidden` and `refresh`, the last
 * called every `every` seconds while it shows.
 */
export function open(screen) {
  const before = top();
  if (before) {
    hide(before);
    before.element.hidden = true;
    history.pushState({ depth: stack.length }, '');
  }
  stack.push(screen);
  screen.element.classList.add('screen');
  root.append(screen.element);
  show(screen);
  return screen;
}

function show(screen) {
  screen.shown?.();
  if (screen.refresh) {
    screen.timer = setInterval(() => { if (!document.hidden) screen.refresh(); }, (screen.every || 15) * 1000);
  }
}

function hide(screen) {
  clearInterval(screen.timer);
  screen.hidden?.();
}

/** Goes back, and then does something else if asked to. */
export function back(then) {
  if (sheet) return closeSheet(then);
  popping = then || null;
  history.back();
}

/** Closes screens until this one shows. */
export function backTo(screen, then) {
  const steps = stack.length - 1 - stack.indexOf(screen);
  if (steps <= 0) return then?.();
  popping = then || null;
  history.go(-steps);
}

export const first = () => stack[0];

addEventListener('popstate', event => {
  if (sheet) {
    sheet.remove();
    sheet = null;
  }
  const depth = event.state?.depth || 0;
  if (stack.length - 1 > depth) {
    hide(top());
    while (stack.length - 1 > depth) stack.pop().element.remove();
    top().element.hidden = false;
    show(top());
  }
  const then = popping;
  popping = null;
  then?.();
});

document.addEventListener('visibilitychange', () => {
  const screen = top();
  if (!screen) return;
  if (document.hidden) screen.hidden?.();
  else {
    screen.shown?.();
    screen.refresh?.();
  }
});

export function page(title, ...bar) {
  const list = h('div.list');
  const heading = h('h1.one', null, title);
  const element = h('div', null, h('div.bar', null, icon('‹', 'Back', () => back()), heading, bar), list);
  return { element, list, heading };
}

let sheet = null;

export function openSheet(title, ...content) {
  if (sheet) sheet.remove();
  else history.pushState({ depth: stack.length - 1 }, '');
  sheet = h('div.shade', { onclick: event => { if (event.target === sheet) closeSheet(); } },
    h('div.sheet', { role: 'dialog', 'aria-label': title }, h('h2', null, title), content));
  root.append(sheet);
}

/** Long searches wait for this, or the wheels would lag behind the finger. */
export async function sheetClosed() {
  while (sheet) await new Promise(done => setTimeout(done, 100));
}

export function closeSheet(then) {
  if (!sheet) return then?.();
  popping = then || null;
  history.back();
}

export function choose(title, names, chosen, onpick) {
  openSheet(title, names.map((name, i) => {
    const [first, ...more] = [name].flat();
    return h('button.option', { class: i === chosen ? 'on' : '', onclick: () => closeSheet(() => onpick(i)) },
      h('span', null, first, more.map(line => h('div.small.muted', null, line))));
  }));
}

/** Asks for a short text. */
export function askText(title, value, action, ondone) {
  const field = h('input', { type: 'text', value, 'aria-label': title, enterKeyHint: 'done' });
  const done = () => { const text = field.value.trim(); if (text) closeSheet(() => ondone(text)); };
  field.addEventListener('keydown', event => { if (event.key === 'Enter') done(); });
  openSheet(title, h('div.search', null, field), button(action, done, true));
  field.focus();
  field.select();
}

let toastTimer;
export function toast(text) {
  document.querySelector('.toast')?.remove();
  clearTimeout(toastTimer);
  const element = h('div.toast', { role: 'status' }, text);
  root.append(element);
  toastTimer = setTimeout(() => element.remove(), 4500);
}

export async function share(text) {
  try {
    if (navigator.share) return await navigator.share({ text });
    await navigator.clipboard.writeText(text);
    toast('Copied');
  } catch (error) {
    if (error.name !== 'AbortError') toast("Couldn't share it");
  }
}
