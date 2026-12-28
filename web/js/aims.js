// The kinds of route to choose from, by the route search's numbers and in the order they show.
import * as store from './store.js';

export const FASTEST = 0;
export const CHEAPEST = 5;
const PRICES_HIDDEN = 4;

const AIMS = [
  { id: FASTEST, name: 'Fastest', text: 'The soonest arrival' },
  { id: CHEAPEST, name: 'Cheapest', text: 'The lowest price, up to 90 min later' },
  { id: 4, name: 'Easiest', text: 'A bit of each: less walking, fewer changes, less risk' },
  { id: 2, name: 'Fewest changes', text: 'Up to 45 min longer for each change less' },
  { id: 1, name: 'Least walking', text: 'Up to 6 min longer for each minute less on foot' },
  { id: 3, name: 'Safest', text: 'The lowest chance of missing a bus' },
];

/** Without prices there is no cheapest. */
export const offered = () => AIMS.filter(aim => aim.id !== CHEAPEST || store.get('discount') !== PRICES_HIDDEN);

/** The one with this number, or the fastest if it isn't offered. */
export const aimOf = id => offered().find(aim => aim.id === id) || AIMS[0];

export const usualAim = () => aimOf(store.get('aim'));

/** The order to work them out in. The cheapest takes the longest. */
export const searchOrder = first => [...new Set([first, FASTEST, 4, 2, 1, 3, CHEAPEST])];
