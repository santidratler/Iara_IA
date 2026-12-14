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
  if (req.headers.has("range") || /\.(mp4|webm)$/i.test(url.pathname)) return;   // el video del tutorial va directo (no se guarda)
  e.respondWith((async () => {
    try {
      const r = await fetch(req, { cache: "no-store" });
      if (r.ok && r.status === 200) { const c = await caches.open(CACHE); c.put(req.mode === "navigate" ? "./index.html" : req, r.clone()).catch(() => {}); }
      return r;
    } catch (err) {
      const guardado = await caches.match(req.mode === "navigate" ? "./index.html" : req, { ignoreSearch: true });
      if (guardado) return guardado;
      throw err;
    }
  })());
});
// Cuando Iara avisa un recordatorio y tocás la notificación, se abre la app
self.addEventListener("notificationclick", (e) => {
  e.notification.close();
  e.waitUntil(self.clients.matchAll({ type: "window" }).then(ws => ws.length ? ws[0].focus() : self.clients.openWindow("./")));
});
