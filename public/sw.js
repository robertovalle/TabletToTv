// Isolate the offline cache from other GitHub Pages projects on the same origin.
const PREFIX = 'tablettotv:' + self.registration.scope + ':';
const CACHE = PREFIX + 'v3';
const ASSETS = ['./', './index.html', './styles.css', './app.js', './manifest.webmanifest'];
self.addEventListener('install', event => event.waitUntil(caches.open(CACHE).then(cache => cache.addAll(ASSETS))));
self.addEventListener('activate', event => event.waitUntil(caches.keys().then(keys => Promise.all(keys.filter(key => key.startsWith(PREFIX) && key !== CACHE).map(key => caches.delete(key))))));
self.addEventListener('fetch', event => {
  if (event.request.method !== 'GET' || new URL(event.request.url).origin !== self.location.origin) return;
  // Network first so an online launch gets the newest app. Never store external media.
  const path = new URL(event.request.url).pathname;
  const files = ASSETS.map(asset => new URL(asset, self.location.href).pathname);
  if (!files.includes(path)) return;
  event.respondWith(fetch(event.request).then(response => {
    if (response.ok) { const copy = response.clone(); caches.open(CACHE).then(cache => cache.put(event.request, copy)); }
    return response;
  }).catch(() => caches.open(CACHE).then(cache => cache.match(event.request).then(response => response || (event.request.mode === 'navigate' ? cache.match('./index.html') : Response.error())))));
});
