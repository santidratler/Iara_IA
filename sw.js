// Service worker de Iara: deja instalarla como app y que abra aunque no haya internet.
// Siempre intenta traer lo más nuevo de GitHub; si no hay conexión, usa la última copia guardada.
const CACHE = "iara-app";
const BASICO = ["./", "./index.html", "./manifest.json", "./icono-192.png", "./icono-512.png", "./icono-maskable.png", "./favicon.png"];

self.addEventListener("install", (e) => {
  e.waitUntil(caches.open(CACHE).then(c => c.addAll(BASICO)).then(() => self.skipWaiting()));
});
self.addEventListener("activate", (e) => {
  e.waitUntil(caches.keys().then(ks => Promise.all(ks.filter(k => k !== CACHE).map(k => caches.delete(k)))).then(() => self.clients.claim()));
});
self.addEventListener("fetch", (e) => {
  const req = e.request, url = new URL(req.url);
  if (req.method !== "GET" || url.origin !== location.origin) return;   // Firebase, buscador, voces, etc.: directo a internet
  e.respondWith((async () => {
    try {
      const r = await fetch(req, { cache: "no-store" });
      if (r.ok) { const c = await caches.open(CACHE); c.put(req.mode === "navigate" ? "./index.html" : req, r.clone()); }
      return r;
    } catch (err) {
      const guardado = await caches.match(req.mode === "navigate" ? "./index.html" : req, { ignoreSearch: true });
      if (guardado) return guardado;
      throw err;
    }
  })());
});
