// Knows when a finger or a list is moving. Drawing a list again takes it from under the finger, so that waits.

const SETTLE_MILLIS = 150;

let isTouched = false;
let movedAt = -SETTLE_MILLIS;

document.addEventListener('scroll', () => { movedAt = performance.now(); }, { capture: true, passive: true });
document.addEventListener('touchstart', ({ target }) => {
  isTouched = true;
  // A touch ends where it began, even if that has left the page by then.
  const end = event => {
    if (event.touches.length) return;
    isTouched = false;
    target.removeEventListener('touchend', end);
    target.removeEventListener('touchcancel', end);
  };
  target.addEventListener('touchend', end);
  target.addEventListener('touchcancel', end);
}, { capture: true, passive: true });

export const isStill = () => !isTouched && performance.now() - movedAt >= SETTLE_MILLIS;

export async function still() {
  while (!isStill()) await new Promise(done => setTimeout(done, 50));
}

/** Makes a drawing function that waits until nothing moves. Draws once, however often it was asked to meanwhile. */
export function whenStill(draw) {
  let isWaiting = false;
  return async () => {
    if (isWaiting) return;
    if (!isStill()) {
      isWaiting = true;
      await still();
      isWaiting = false;
    }
    draw();
  };
}
