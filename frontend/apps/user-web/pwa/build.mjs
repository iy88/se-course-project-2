import { injectManifest } from "workbox-build";
import { createHash } from "node:crypto";
import { readFile, writeFile } from "node:fs/promises";

const swDest = "dist/sw.js";
const { warnings } = await injectManifest({
  swSrc: "pwa/worker.js",
  swDest,
  globDirectory: "dist",
  globPatterns: [
    "offline.html",
    "offline.js",
    "manifest.webmanifest",
    "kejian-*.png",
    "static/js/*.js",
    "static/css/*.css",
  ],
});
if (warnings.length) throw new Error(warnings.join("\n"));
const worker = await readFile(swDest, "utf8");
const version = createHash("sha256").update(worker).digest("hex").slice(0, 20);
await writeFile(swDest, worker.replace("__SHELL_VERSION__", version));
