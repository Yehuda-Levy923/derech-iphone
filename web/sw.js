// Keeps the app's own files so that it opens without a connection, and swaps them when there's a new version.
const VERSION = 'dev';
const FILES = [];

self.addEventListener('install', event => {
  event.waitUntil(caches.open(`derech-${VERSION}`)
    .then(cache => cache.addAll(FILES.map(file => new Request(file, { cache: 'reload' }))))
    .then(() => self.skipWaiting()));
});

self.addEventListener('activate', event => {
  event.waitUntil(caches.keys()
    .then(names => Promise.all(names.filter(name => /^derech-(?!data$)/.test(name) && name !== `derech-${VERSION}`).map(name => caches.delete(name))))
    .then(() => self.clients.claim()));
});

self.addEventListener('fetch', event => {
  const url = new URL(event.request.url);
  if (event.request.method !== 'GET' || url.origin !== location.origin || url.pathname.includes('/data/')) return;
  event.respondWith(caches.open(`derech-${VERSION}`)
    .then(cache => cache.match(event.request, { ignoreSearch: true })
      .then(found => found || (event.request.mode === 'navigate' && cache.match('./')) || fetch(event.request))));
});
