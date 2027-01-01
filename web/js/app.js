// Starts the app: the timetable, the three tabs, and updates.
import { h, replace, button, open, backTo, first, top } from './ui.js';
import * as core from './core.js';
import { rideNow } from './ride.js';
import * as route from './route.js';
import * as browse from './browse.js';
import * as maps from './maps.js';

export const version = '1.9.2';

const TABS = [['Route', route], ['Lines & stops', browse], ['Map', maps]];
const CHECK_EVERY = 3600;
const isInstalled = navigator.standalone || matchMedia('(display-mode: standalone)').matches;

let tab = 0;
let tabs = null;
let main = null;
let checkedAt = 0;
let hasNewVersion = false;

function showTab(index) {
  if (index !== tab) TABS[tab][1].hidden();
  tab = index;
  TABS.forEach(([, content], i) => { content.element.hidden = i !== tab; });
  replace(tabs, TABS.map(([name], i) => h('button', { class: i === tab ? 'on' : '', role: 'tab', 'aria-selected': String(i === tab), onclick: () => { if (i !== tab) showTab(i); } }, name)));
  TABS[tab][1].shown();
}

/** Goes back to the first tab and searches there, or only shows it when there's no place. */
export function searchFor(place, from) {
  backTo(first(), () => {
    if (tab !== 0) showTab(0);
    if (place) route.goTo(place, from);
  });
}

function openMain() {
  tabs = h('div.tabs', { role: 'tablist' });
  main = open({
    element: h('div', null, TABS.map(([, content]) => content.element), tabs),
    shown: () => showTab(tab),
    hidden: () => TABS[tab][1].hidden(),
    refresh: () => TABS[tab][1].refresh(),
  });
}

/** Shown until a timetable has been downloaded. */
function openFirst() {
  const content = h('div.first');
  const screen = { element: h('div', null, h('div.list', null, content)) };
  const draw = (...rest) => replace(content, h('h1', null, 'Derech'),
    h('p', null, "The fastest way there by bus, train and light rail, with live times and prices."), rest);
  const install = !isInstalled && h('div.block', { style: 'margin:12px 0' },
    h('div.medium', null, 'To keep it on your phone like an app:'),
    h('div', null, "1. Tap Share, the square with an arrow. On some iPhones it's under ⋯"),
    h('div', null, '2. Tap Add to Home Screen, then Add'),
    h('div', null, '3. Open Derech from its new icon'),
    h('div', { dir: 'rtl', style: 'margin-top:10px' }, 'כדי לשמור אותה כאפליקציה: ״שיתוף״, ״הוספה למסך הבית״, ״הוספה״, ואז לפתוח מהסמל החדש.'));

  async function load() {
    const bar = h('div', { style: 'width:0' });
    const text = h('p', null, 'Getting the timetable…');
    draw(install, text, h('div.progress', null, bar), h('p.small.muted', null, 'About 12 MB. After that, routes work without a connection.'));
    core.state.onprogress = percent => {
      bar.style.width = `${percent}%`;
      text.textContent = `Getting the timetable, ${percent}%`;
    };
    try {
      await core.update();
      core.state.onprogress = null;
      location.reload();
    } catch (error) {
      draw(h('p.bad', null, `Couldn't get the timetable: ${error.message}.`), button('Try again', load, true));
    }
  }

  open(screen);
  if (isInstalled || !/iPhone|iPad|iPod/.test(navigator.userAgent)) load();
  else draw(install, button('Use it here in the browser', load));
}

/** Gets a newer version if there is one, and starts it. Answers whether there was. */
export async function findNewVersion() {
  const registration = await navigator.serviceWorker?.getRegistration();
  await registration?.update().catch(() => {});
  if (!hasNewVersion && !registration?.installing && !registration?.waiting) return false;
  if (!hasNewVersion) await new Promise(done => navigator.serviceWorker.addEventListener('controllerchange', done, { once: true }));
  location.reload();
  return true;
}

/** Looks for a newer timetable and a newer version now and then, but never while someone is in the middle of something. */
async function checkForUpdates() {
  const seconds = Date.now() / 1000;
  if (document.hidden || rideNow() || top() !== main || !route.isIdle()) return;
  if (hasNewVersion) return location.reload();
  if (seconds - checkedAt < CHECK_EVERY) return;
  checkedAt = seconds;
  navigator.serviceWorker?.getRegistration().then(registration => registration?.update()).catch(() => {});
  try {
    await core.update();
  } catch {
    // The stored one still works. It is tried again later.
  }
}

async function start() {
  history.replaceState({ depth: 0 }, '');
  if (navigator.serviceWorker?.controller) {
    navigator.serviceWorker.addEventListener('controllerchange', () => { hasNewVersion = true; });
  }
  navigator.serviceWorker?.register('sw.js').catch(() => {});
  navigator.storage?.persist?.();
  const starting = setTimeout(() => replace(document.getElementById('app'), h('div.first', null, h('h1', null, 'Derech'), h('p.muted', null, 'Opening…'))), 700);
  try {
    const timetable = await core.start();
    clearTimeout(starting);
    replace(document.getElementById('app'));
    if (!timetable) return openFirst();
    openMain();
    setTimeout(checkForUpdates, 4000);
    setInterval(checkForUpdates, 60000);
    document.addEventListener('visibilitychange', checkForUpdates);
  } catch (error) {
    clearTimeout(starting);
    replace(document.getElementById('app'), h('div.first', null, h('h1', null, 'Derech'),
      h('p.bad', null, `It couldn't start on this phone: ${error.message}`), h('p', null, 'It needs iOS 16.4 or newer.'),
      button('Try again', () => location.reload(), true)));
  }
}

start();
