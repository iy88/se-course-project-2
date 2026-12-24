const prefix = "kejian-user-shell-";
const cacheName = prefix + "__SHELL_VERSION__";
const assets = new Set(self.__WB_MANIFEST.map(({ url }) => new URL(url, self.location.href).href));
const route =
  /^\/(?:$|(?:account|activate|courses|dashboard|feedback|forbidden|forgot-password|login|notifications|qa|questions|recent-browsing|register|semantic-network|teacher|teacher-qualification-applications)(?:\/|$))/u;

self.addEventListener("install", (event) => {
  event.waitUntil(
    caches.open(cacheName).then((cache) =>
      cache.addAll(
        [...assets].map(
          (url) =>
            new Request(url, {
              credentials: "omit",
              cache: "reload",
              redirect: "error",
            }),
        ),
      ),
    ),
  );
});

async function activate() {
  const old = (await caches.keys()).filter((key) => key.startsWith(prefix) && key !== cacheName);
  await Promise.all(old.map((key) => caches.delete(key)));
  await self.clients.claim();
}

self.addEventListener("activate", (event) => event.waitUntil(activate()));
self.addEventListener("message", (event) => {
  if (event.data === "activate-update") event.waitUntil(self.skipWaiting());
});

async function cached(request, fallback) {
  const cache = await caches.open(cacheName);
  return (await cache.match(request)) ?? fallback();
}

self.addEventListener("fetch", (event) => {
  const { request } = event;
  if (request.method !== "GET") return;
  const url = new URL(request.url);
  if (url.origin !== self.location.origin) return;
  if (assets.has(url.href)) {
    event.respondWith(cached(request, () => fetch(request)));
  } else if (request.mode === "navigate" && route.test(url.pathname)) {
    event.respondWith(fetch(request).catch(() => cached("/offline.html", () => Response.error())));
  }
});
