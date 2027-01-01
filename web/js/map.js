// A map drawn from OpenStreetMap's tiles, with stops, buses and routes on it.
import { h } from './ui.js';

const TILES = 'https://tile.openstreetmap.org/';
const TILE = 256;
const MOST_TILES = 300;
const tiles = new Map();

const worldX = lon => (lon + 180) / 360;
const worldY = lat => {
  const sine = Math.sin(Math.max(-85, Math.min(85, lat)) * Math.PI / 180);
  return 0.5 - Math.log((1 + sine) / (1 - sine)) / (4 * Math.PI);
};
const lonAt = x => x * 360 - 180;
const latAt = y => Math.atan(Math.sinh(Math.PI * (1 - 2 * y))) * 180 / Math.PI;
const isNight = matchMedia('(prefers-color-scheme: dark)');

export class TileMap {
  /** @param options.cross marks the middle of the map */
  constructor({ ontap, onmove, cross, height } = {}) {
    this.lat = 31.78;
    this.lon = 35.21;
    this.zoom = 12;
    this.markers = [];
    this.tracks = [];
    this.labels = [];
    this.user = null;
    this.ontap = ontap;
    this.onmove = onmove;
    this.canvas = h('canvas');
    this.status = h('div.status', { hidden: true });
    this.element = h('div.map', { style: height ? `height:${height}px` : 'flex:1', role: 'application', 'aria-label': 'Map' },
      this.canvas,
      cross && h('div.cross'),
      this.status,
      h('div.zoom', null,
        h('button', { 'aria-label': 'Zoom in', onclick: () => this.zoomBy(1) }, '+'),
        h('button', { 'aria-label': 'Zoom out', onclick: () => this.zoomBy(-1) }, '–')),
      h('button.me', { 'aria-label': 'Show where I am', onclick: () => this.showUser() }, '◎'),
      h('a.credit', { href: 'https://www.openstreetmap.org/copyright', target: '_blank', rel: 'noopener' }, '© OpenStreetMap'));
    this.watchFingers();
    new ResizeObserver(() => this.resize()).observe(this.element);
  }

  get worldSize() { return TILE * 2 ** this.zoom; }

  say(text) {
    this.status.hidden = !text;
    this.status.textContent = text || '';
  }

  resize() {
    const { clientWidth: width, clientHeight: height } = this.element;
    if (!width || !height) return;
    const ratio = Math.min(3, devicePixelRatio || 1);
    this.width = width;
    this.height = height;
    this.ratio = ratio;
    this.canvas.width = width * ratio;
    this.canvas.height = height * ratio;
    if (this.pendingFit) this.fit(this.pendingFit);
    else this.moved();
  }

  /** Replaces what is drawn. */
  show(layers) {
    Object.assign(this, layers);
    this.draw();
  }

  setUser(place) {
    this.user = place;
    this.draw();
  }

  showUser() {
    if (this.user) this.moveTo(this.user.lat, this.user.lon, Math.max(this.zoom, 15));
  }

  moveTo(lat, lon, zoom) {
    this.pendingFit = null;
    this.lat = lat;
    this.lon = lon;
    this.zoom = zoom;
    this.moved();
  }

  moved() {
    this.draw();
    this.onmove?.();
  }

  /** Shows all of these points: latitude and longitude in turn, in millionths. */
  fit(points) {
    if (points.length < 2) return;
    if (!this.width) {
      this.pendingFit = points;
      return;
    }
    this.pendingFit = null;
    let [south, north, west, east] = [90, -90, 180, -180];
    for (let i = 0; i < points.length; i += 2) {
      south = Math.min(south, points[i] / 1e6);
      north = Math.max(north, points[i] / 1e6);
      west = Math.min(west, points[i + 1] / 1e6);
      east = Math.max(east, points[i + 1] / 1e6);
    }
    const width = Math.max(1e-7, worldX(east) - worldX(west));
    const height = Math.max(1e-7, worldY(south) - worldY(north));
    this.zoom = Math.max(6, Math.min(17,
      Math.log2(Math.max(40, this.width - 90) / width / TILE), Math.log2(Math.max(40, this.height - 80) / height / TILE)));
    this.lon = lonAt((worldX(west) + worldX(east)) / 2);
    this.lat = latAt((worldY(south) + worldY(north)) / 2);
    this.moved();
  }

  /** South, north, west and east edges. */
  box() {
    const [x, y, size] = [worldX(this.lon), worldY(this.lat), this.worldSize];
    const [halfX, halfY] = [(this.width || 1) / 2 / size, (this.height || 1) / 2 / size];
    return [latAt(y + halfY), latAt(y - halfY), lonAt(x - halfX), lonAt(x + halfX)];
  }

  screenX(lon) { return (worldX(lon) - worldX(this.lon)) * this.worldSize + this.width / 2; }
  screenY(lat) { return (worldY(lat) - worldY(this.lat)) * this.worldSize + this.height / 2; }

  pan(dx, dy) {
    const size = this.worldSize;
    this.lon = lonAt(Math.max(0, Math.min(1, worldX(this.lon) - dx / size)));
    this.lat = latAt(Math.max(0, Math.min(1, worldY(this.lat) - dy / size)));
    this.moved();
  }

  zoomBy(change, x = this.width / 2, y = this.height / 2) {
    const [offsetX, offsetY] = [x - this.width / 2, y - this.height / 2];
    const atX = worldX(this.lon) + offsetX / this.worldSize;
    const atY = worldY(this.lat) + offsetY / this.worldSize;
    this.zoom = Math.max(6, Math.min(19, this.zoom + change));
    this.lon = lonAt(atX - offsetX / this.worldSize);
    this.lat = latAt(atY - offsetY / this.worldSize);
    this.moved();
  }

  watchFingers() {
    const fingers = new Map();
    let start = null;
    let tappedAt = 0;
    const spread = () => {
      const [a, b] = [...fingers.values()];
      return { distance: Math.hypot(a.x - b.x, a.y - b.y), x: (a.x + b.x) / 2, y: (a.y + b.y) / 2 };
    };
    const at = event => {
      const bounds = this.canvas.getBoundingClientRect();
      return { x: event.clientX - bounds.left, y: event.clientY - bounds.top };
    };
    this.canvas.addEventListener('pointerdown', event => {
      this.canvas.setPointerCapture?.(event.pointerId);
      fingers.set(event.pointerId, at(event));
      start = fingers.size === 1 ? { ...at(event), moved: false } : null;
    });
    this.canvas.addEventListener('pointermove', event => {
      const before = fingers.get(event.pointerId);
      if (!before) return;
      const after = at(event);
      if (fingers.size === 2) {
        const old = spread();
        fingers.set(event.pointerId, after);
        const now = spread();
        this.pan(now.x - old.x, now.y - old.y);
        this.zoomBy(Math.log2(Math.max(1, now.distance) / Math.max(1, old.distance)), now.x, now.y);
        return;
      }
      if (start && !start.moved && Math.hypot(after.x - start.x, after.y - start.y) < 6) return;
      if (start) start.moved = true;
      fingers.set(event.pointerId, after);
      this.pan(after.x - before.x, after.y - before.y);
    });
    const lift = event => {
      fingers.delete(event.pointerId);
      if (event.type === 'pointercancel' || !start || start.moved || fingers.size) return;
      const { x, y } = start;
      start = null;
      if (Date.now() - tappedAt < 300) {
        tappedAt = 0;
        clearTimeout(this.tapTimer);
        return this.zoomBy(1, x, y);
      }
      tappedAt = Date.now();
      this.tapTimer = setTimeout(() => this.ontap?.(this.markerAt(x, y), x, y), 260);
    };
    this.canvas.addEventListener('pointerup', lift);
    this.canvas.addEventListener('pointercancel', lift);
    this.canvas.addEventListener('wheel', event => {
      event.preventDefault();
      const { x, y } = at(event);
      this.zoomBy(-event.deltaY / 300, x, y);
    }, { passive: false });
  }

  markerAt(x, y) {
    let nearest = null;
    let best = 28;
    for (const marker of this.markers) {
      const distance = Math.hypot(this.screenX(marker.lon) - x, this.screenY(marker.lat) - y) - (marker.kind === 'bus' ? 6 : 0);
      if (distance < best) {
        best = distance;
        nearest = marker;
      }
    }
    return nearest;
  }

  draw() {
    if (this.drawing) return;
    this.drawing = requestAnimationFrame(() => {
      this.drawing = 0;
      if (this.width && this.element.isConnected) this.paint();
    });
  }

  tile(level, x, y) {
    const key = `${level}/${x}/${y}`;
    let image = tiles.get(key);
    if (image) {
      // The most recently used stay longest.
      tiles.delete(key);
      tiles.set(key, image);
    } else if (this.wants) {
      image = new Image();
      image.onload = () => this.draw();
      image.onerror = () => setTimeout(() => tiles.delete(key), 15000);
      image.src = `${TILES}${key}.png`;
      tiles.set(key, image);
      if (tiles.size > MOST_TILES) tiles.delete(tiles.keys().next().value);
    }
    return image?.complete && image.naturalWidth ? image : null;
  }

  paint() {
    const { canvas, width, height, ratio } = this;
    const context = canvas.getContext('2d');
    const style = getComputedStyle(document.documentElement);
    const color = name => style.getPropertyValue(name).trim();
    context.setTransform(ratio, 0, 0, ratio, 0, 0);
    context.fillStyle = color('--surface');
    context.fillRect(0, 0, width, height);
    this.paintTiles(context, width, height);
    if (isNight.matches) {
      // Inverting the light map keeps it readable at night.
      context.globalCompositeOperation = 'difference';
      context.fillStyle = '#e4e8ee';
      context.fillRect(0, 0, width, height);
      context.globalCompositeOperation = 'saturation';
      context.fillStyle = '#808080';
      context.fillRect(0, 0, width, height);
      context.globalCompositeOperation = 'source-over';
    }
    for (const track of this.tracks) this.paintTrack(context, track, color);
    const isClose = this.zoom >= 16.5;
    for (const marker of this.markers) if (marker.kind !== 'bus') this.paintStop(context, marker, isClose, color);
    for (const label of this.labels) this.paintText(context, label.text, this.screenX(label.lon), this.screenY(label.lat), 12, color('--ink'), color('--bg'));
    for (const marker of this.markers) if (marker.kind === 'bus') this.paintBus(context, marker, color);
    if (this.user) this.paintUser(context, color);
  }

  paintTiles(context, width, height) {
    const level = Math.max(6, Math.min(19, Math.floor(this.zoom + 0.25 + Math.log2(Math.min(2, this.ratio)) / 2)));
    const count = 2 ** level;
    const size = this.worldSize / count;
    const left = worldX(this.lon) * this.worldSize - width / 2;
    const above = worldY(this.lat) * this.worldSize - height / 2;
    for (let y = Math.max(0, Math.floor(above / size)); y * size < above + height && y < count; y++) {
      for (let x = Math.max(0, Math.floor(left / size)); x * size < left + width && x < count; x++) {
        const [atX, atY] = [x * size - left, y * size - above];
        this.wants = true;
        const image = this.tile(level, x, y);
        this.wants = false;
        if (image) {
          context.drawImage(image, atX, atY, size + 0.5, size + 0.5);
          continue;
        }
        // Until it arrives, part of a coarser one fills the gap.
        for (let up = 1; up <= 4; up++) {
          const coarse = this.tile(level - up, x >> up, y >> up);
          if (!coarse) continue;
          const side = TILE / 2 ** up;
          const mask = 2 ** up - 1;
          context.drawImage(coarse, (x & mask) * side, (y & mask) * side, side, side, atX, atY, size + 0.5, size + 0.5);
          break;
        }
      }
    }
  }

  paintTrack(context, { points, color, walk, car }, theme) {
    const isDotted = walk || car;
    context.beginPath();
    for (let i = 0; i < points.length; i += 2) {
      context.lineTo(this.screenX(points[i + 1] / 1e6), this.screenY(points[i] / 1e6));
    }
    context.lineJoin = context.lineCap = 'round';
    context.strokeStyle = theme('--bg');
    context.lineWidth = isDotted ? 7 : 9;
    if (!isDotted) context.stroke();
    context.setLineDash(isDotted ? [1, 9] : []);
    context.strokeStyle = walk ? theme('--ink') : car ? theme('--accent') : color;
    context.lineWidth = 5;
    context.stroke();
    context.setLineDash([]);
  }

  paintStop(context, marker, isClose, theme) {
    const [x, y] = [this.screenX(marker.lon), this.screenY(marker.lat)];
    if (x < -20 || y < -20 || x > this.width + 20 || y > this.height + 20) return;
    const half = marker.kind === 'end' ? 8 : 6;
    context.fillStyle = theme('--bg');
    context.fillRect(x - half, y - half, half * 2, half * 2);
    context.fillStyle = marker.color;
    context.fillRect(x - half + 2, y - half + 2, half * 2 - 4, half * 2 - 4);
    if (isClose && marker.code) this.paintText(context, String(marker.code), x, y + half + 10, 11, theme('--ink'), theme('--bg'));
  }

  paintText(context, text, x, y, size, ink, back) {
    if (x < -60 || y < -20 || x > this.width + 60 || y > this.height + 20) return;
    context.font = `600 ${size}px -apple-system, system-ui, sans-serif`;
    context.textAlign = 'center';
    context.textBaseline = 'middle';
    const width = context.measureText(text).width + 8;
    context.fillStyle = back;
    context.fillRect(x - width / 2, y - size * 0.75, width, size * 1.5);
    context.fillStyle = ink;
    context.fillText(text, x, y + 0.5);
  }

  paintBus(context, bus, theme) {
    const [x, y] = [this.screenX(bus.lon), this.screenY(bus.lat)];
    if (x < -40 || y < -40 || x > this.width + 40 || y > this.height + 40) return;
    context.font = '700 13px -apple-system, system-ui, sans-serif';
    const half = Math.max(15, context.measureText(bus.badge.text).width / 2 + 6);
    if (bus.bearing >= 0) {
      context.save();
      context.translate(x, y);
      context.rotate(bus.bearing * Math.PI / 180);
      context.fillStyle = theme('--ink');
      context.beginPath();
      context.moveTo(0, -half - 12);
      context.lineTo(8, -half - 1);
      context.lineTo(-8, -half - 1);
      context.fill();
      context.restore();
    }
    context.fillStyle = theme('--bg');
    context.fillRect(x - half - 2, y - 14, half * 2 + 4, 28);
    this.paintBadge(context, bus.badge, x, y, half);
  }

  paintBadge(context, badge, x, y, half) {
    context.fillStyle = badge.color;
    context.fillRect(x - half, y - 12, half * 2, 24);
    context.fillStyle = '#fff';
    context.textAlign = 'center';
    context.textBaseline = 'middle';
    context.fillText(badge.text, x, y + 0.5);
  }

  paintUser(context, theme) {
    const [x, y] = [this.screenX(this.user.lon), this.screenY(this.user.lat)];
    const metre = this.worldSize / (40075017 * Math.cos(this.user.lat * Math.PI / 180));
    const circle = (radius, color) => {
      context.beginPath();
      context.arc(x, y, radius, 0, 2 * Math.PI);
      context.fillStyle = color;
      context.fill();
    };
    context.globalAlpha = 0.15;
    circle(Math.min(this.width, (this.user.accuracy || 0) * metre), theme('--accent'));
    context.globalAlpha = 1;
    circle(10, theme('--bg'));
    circle(7, theme('--accent'));
  }
}

/** Puts the lines, stops, walking times and buses of an answer on a map. */
export function drawAnswer(map, { tracks, stops, labels, buses }) {
  map.show({
    tracks, labels,
    markers: [
      ...stops.map(stop => ({ ...stop, kind: 'stop', stop })),
      ...buses.map(bus => ({ ...bus, kind: 'bus' })),
    ],
  });
}

export const allPoints = ({ tracks }) => tracks.flatMap(track => track.points);
