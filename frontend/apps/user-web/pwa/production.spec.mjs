import { readFile } from "node:fs/promises";
import { createServer } from "node:http";
import { extname } from "node:path";
import { expect, test } from "@playwright/test";
import { createAccountDouble } from "../e2e/support/fake-account-api.mjs";

const types = {
  ".html": "text/html",
  ".js": "text/javascript",
  ".webmanifest": "application/manifest+json",
  ".png": "image/png",
  ".css": "text/css",
};

async function serve(app) {
  const dist = new URL("../../" + app + "/dist/", import.meta.url);
  const fixture = { upgrade: false, online: true };
  const server = createServer(async (req, res) => {
    if (!fixture.online) return res.destroy();
    const path = new URL(req.url, "http://localhost").pathname;
    if (path === "/api/v1/public/course-categories") {
      res.writeHead(200, { "Content-Type": "application/json" });
      return res.end(JSON.stringify({ items: [] }));
    }
    if (path === "/api/v1/account/session") return res.writeHead(401).end();
    if (path.startsWith("/api/") || path.startsWith("/objects/")) {
      res.writeHead(200, { "Cache-Control": "no-store", "Access-Control-Allow-Origin": "*" });
      return res.end("private-marker-" + req.method);
    }
    const file = new URL("." + (extname(path) ? path : "/index.html"), dist);
    try {
      let content = await readFile(file);
      if (path === "/sw.js" && fixture.upgrade) {
        content = content
          .toString()
          .replace("const cacheName = prefix +", 'const cacheName = prefix + "v2-" +');
      }
      res.writeHead(200, {
        "Content-Type": types[extname(path)] ?? "text/html",
        "Cache-Control": "no-cache",
      });
      res.end(content);
    } catch {
      res.writeHead(404).end();
    }
  });
  await new Promise((resolve) => server.listen(0, "127.0.0.1", resolve));
  fixture.origin = "http://127.0.0.1:" + server.address().port;
  fixture.close = () => {
    server.close();
    server.closeAllConnections();
  };
  return fixture;
}

let user;
let admin;
test.beforeEach(async () => {
  user = await serve("user-web");
  admin = await serve("admin-web");
});
test.afterEach(() => {
  user.close();
  admin.close();
});

async function controlled(page) {
  await page.waitForFunction(() =>
    navigator.serviceWorker.controller?.scriptURL.endsWith("/sw.js"),
  );
}

// Context-wide offline emulation can deliver the page's online event before the
// service worker regains its network. Let the origin drop real requests and
// control only the page's connectivity signal, in that order on reconnect.
async function offlineRefresh(page, context, beforeReload) {
  const cdp = await context.newCDPSession(page);
  const setOffline = (offline) =>
    cdp.send("Network.overrideNetworkState", {
      offline,
      latency: 0,
      downloadThroughput: -1,
      uploadThroughput: -1,
    });
  user.online = false;
  await setOffline(true);
  await beforeReload?.();
  const response = await page.reload();
  expect(response.fromServiceWorker()).toBe(true);
  await expect(page).toHaveTitle("课笺 · 已离线");
  await expect(page.getByRole("button", { name: "重新连接" })).toBeVisible();
  return async () => {
    const check = page.waitForResponse(
      (response) =>
        response.request().method() === "GET" &&
        response.url() === user.origin + "/api/v1/account/session",
    );
    user.online = true;
    await setOffline(false);
    return (await check).status();
  };
}

test("TC-A-33 installation, private request bypass and separate admin origin", async ({
  page,
  context,
}) => {
  await createAccountDouble().attach(page);
  await page.goto(user.origin + "/login");
  await controlled(page);
  const cdp = await context.newCDPSession(page);
  await expect
    .poll(async () => (await cdp.send("Page.getInstallabilityErrors")).installabilityErrors)
    .toEqual([]);
  const manifest = await page.evaluate(async () => {
    const link = document.querySelector('link[rel="manifest"]');
    return (await fetch(link.href)).json();
  });
  expect(manifest).toMatchObject({ id: "/", scope: "/", start_url: "/", display: "standalone" });
  expect(manifest.icons.some((icon) => icon.purpose === "maskable")).toBeTruthy();
  expect(
    await page.evaluate(() =>
      window.dispatchEvent(new Event("beforeinstallprompt", { cancelable: true })),
    ),
  ).toBe(true);
  await expect(page.getByRole("button", { name: "安装课笺" })).toHaveCount(0);
  const paths = [
    "/api/v1/qa/messages",
    "/api/v1/sse",
    "/objects/report?signature=example",
    admin.origin + "/objects/upload",
  ];
  for (const url of paths) {
    const response = page.waitForResponse(new URL(url, user.origin).href);
    expect(await page.evaluate(async (path) => (await fetch(path)).text(), url)).toBe(
      "private-marker-GET",
    );
    expect((await response).fromServiceWorker()).toBe(false);
  }
  expect(
    await page.evaluate(async () => (await fetch("/api/v1/qa", { method: "POST" })).text()),
  ).toBe("private-marker-POST");
  const entries = await page.evaluate(async () => {
    const result = [];
    for (const key of await caches.keys()) {
      const cache = await caches.open(key);
      for (const req of await cache.keys()) {
        result.push([req.url, (await (await cache.match(req)).text()).includes("private-marker")]);
      }
    }
    return result;
  });
  expect(entries.length).toBeGreaterThan(5);
  for (const [url, privateData] of entries) {
    expect(new URL(url).origin).toBe(user.origin);
    expect(new URL(url).pathname).toMatch(
      /^\/(offline\.(js|html)|static\/.*\.(css|js)|kejian-.*\.png|manifest\.webmanifest)$/,
    );
    expect(privateData).toBe(false);
  }
  const other = await context.newPage();
  await other.goto(admin.origin + "/login");
  await expect(other.locator("#root")).not.toBeEmpty();
  expect(
    await other.evaluate(async () => [
      navigator.serviceWorker.controller,
      (await navigator.serviceWorker.getRegistrations()).length,
    ]),
  ).toEqual([null, 0]);
});

test("TC-A-33 offline deep link hides private data, reconnect checks session again", async ({
  page,
  context,
}) => {
  const account = createAccountDouble();
  account.signInAs("student@example.test");
  await account.attach(page);
  await page.goto(user.origin + "/account");
  await controlled(page);
  await expect(page.getByRole("main").getByText("示例学生")).toBeVisible();
  const reconnect = await offlineRefresh(page, context, async () => {
    await expect(page.getByText("当前已离线")).toBeVisible();
    await expect(page.getByText("示例学生")).toHaveCount(0);
  });
  await expect(page.getByText("示例学生")).toHaveCount(0);
  account.state.signedInEmail = null;
  expect(await reconnect()).toBe(401);
  await expect(page.getByLabel("邮箱")).toBeVisible();
  await expect(page.getByText("示例学生")).toHaveCount(0);
});

test("TC-A-33 course network deep link recovers from an offline refresh", async ({
  page,
  context,
}) => {
  const account = createAccountDouble();
  account.signInAs("student@example.test");
  await account.attach(page);
  const url = user.origin + "/semantic-network?mode=COURSE";
  await page.goto(url);
  await controlled(page);
  await expect(page).toHaveURL(url);
  const reconnect = await offlineRefresh(page, context);
  await expect(page.locator("strong")).toHaveText("课笺");
  expect(await reconnect()).toBe(200);
  await expect(page).toHaveURL(url);
  await expect(page.getByText("当前已离线")).toHaveCount(0);
});

test("TC-A-33 update waits for the last tab to close without interrupting sign-in", async ({
  page,
}) => {
  const account = createAccountDouble();
  await account.attach(page);
  await page.goto(user.origin + "/login");
  await controlled(page);
  user.upgrade = true;
  await page.evaluate(async () => {
    await caches.open("unrelated");
    await (await navigator.serviceWorker.ready).update();
  });
  const waiting = () =>
    page.evaluate(async () => Boolean((await navigator.serviceWorker.ready).waiting));
  await expect.poll(waiting).toBe(true);
  const gate = Promise.withResolvers();
  await page.route("**/api/v1/account/session", async (route) => {
    if (route.request().method() !== "POST") return route.fallback();
    await gate.promise;
    await route.fulfill({ status: 401, json: {} });
  });
  await page.getByLabel("邮箱").fill("student@example.test");
  await page.getByLabel("密码").fill("mock-pass-1234");
  await page.getByRole("button", { name: "登录", exact: true }).click();
  await expect(
    page.getByRole("button", { name: /更新并刷新|提交或上传完成后可更新|稍后/ }),
  ).toHaveCount(0);
  expect(await waiting()).toBe(true);
  const response = page.waitForResponse(
    (r) => r.request().method() === "POST" && r.url().endsWith("/account/session"),
  );
  gate.resolve();
  await response;
  expect(await waiting()).toBe(true);
  await page.goto("about:blank");
  await page.goto(user.origin + "/login");
  await controlled(page);
  await expect
    .poll(() => page.evaluate(() => caches.keys()))
    .toEqual(expect.not.arrayContaining([expect.stringMatching(/^kejian-user-shell-(?!v2-)/)]));
  const keys = await page.evaluate(() => caches.keys());
  expect(keys).toContain("unrelated");
  expect(keys.filter((key) => key.startsWith("kejian-user-shell-"))).toEqual([
    expect.stringContaining("-v2-"),
  ]);
});
