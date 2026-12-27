import assert from "node:assert/strict";
import { createServer, request as httpRequest } from "node:http";
import test from "node:test";
import { setTimeout as delay } from "node:timers/promises";
import { createDevApiProxy, parseBackendPorts } from "../../../frontend/dev-proxy.mjs";

function portAvailable(port) {
  return new Promise((resolve) => {
    const server = createServer();
    server.once("error", () => resolve(false));
    server.listen(port, "127.0.0.1", () => server.close(() => resolve(true)));
  });
}

function request(port, path, options = {}) {
  const body = options.body ?? "";
  const headers = { host: "127.0.0.1:3000", ...options.headers };
  if (body && headers["content-length"] === undefined) {
    headers["content-length"] = String(Buffer.byteLength(body));
  }
  return new Promise((resolve, reject) => {
    const req = httpRequest(
      {
        host: "127.0.0.1",
        port,
        path,
        method: options.method ?? "GET",
        headers,
        agent: false,
      },
      (response) => {
        let text = "";
        response.setEncoding("utf8");
        response.on("data", (chunk) => (text += chunk));
        response.on("end", () => {
          let json;
          try {
            json = JSON.parse(text);
          } catch {
            json = undefined;
          }
          resolve({ status: response.statusCode, headers: response.headers, body: text, json });
        });
      },
    );
    req.on("error", reject);
    req.end(body);
  });
}

function startStub(id, options = {}) {
  const state = {
    healthHits: 0,
    requests: 0,
    hosts: [],
    healthStatus: options.healthStatus ?? 200,
  };
  return new Promise((resolve) => {
    const server = createServer((req, res) => {
      let body = "";
      req.on("data", (chunk) => (body += chunk));
      req.on("end", () => {
        if (req.url === "/readyz") {
          state.healthHits += 1;
          res.writeHead(state.healthStatus, { "Content-Type": "application/json" });
          res.end(JSON.stringify({ status: state.healthStatus === 200 ? "UP" : "DOWN" }));
          return;
        }
        state.hosts.push(req.headers.host);
        state.requests += 1;
        if (options.disconnectAfterWrite && req.method === "POST") {
          res.destroy();
          return;
        }
        if (options.failPath && req.url?.startsWith(options.failPath)) {
          res.writeHead(503, { "Content-Type": "text/plain" });
          res.end("unavailable");
          return;
        }
        res.writeHead(200, { "Content-Type": "application/json" });
        res.end(
          JSON.stringify({
            id,
            method: req.method,
            body,
            host: req.headers.host,
          }),
        );
      });
    });
    server.listen(options.port ?? 0, "127.0.0.1", () => {
      resolve({
        port: server.address().port,
        state,
        closed: false,
        close: () => {
          if (server.listening) {
            return new Promise((done) => server.close(() => done()));
          }
          return Promise.resolve();
        },
      });
    });
  });
}

async function waitFor(predicate, message, timeoutMs = 2000) {
  const deadline = Date.now() + timeoutMs;
  while (Date.now() < deadline) {
    if (await predicate()) return;
    await delay(20);
  }
  throw new Error("Timed out waiting for " + message);
}

test("parseBackendPorts requires an explicit list for one or more APIs", () => {
  assert.deepEqual(parseBackendPorts({ APP_BACKEND_PORTS: "18080, 18081" }), [18080, 18081]);
  assert.deepEqual(
    parseBackendPorts({ APP_BACKEND_PORTS: "18080,18081", APP_BACKEND_PORT: "9000" }),
    [18080, 18081],
  );
  assert.deepEqual(parseBackendPorts({ APP_BACKEND_PORTS: "8080" }), [8080]);
  assert.throws(() => parseBackendPorts({ APP_BACKEND_PORT: "8080" }), /APP_BACKEND_PORTS/);
  for (const ports of ["", " ", "0", "65536", "abc", "18080,", ",18080", "18080,18080"]) {
    assert.throws(() => parseBackendPorts({ APP_BACKEND_PORTS: ports }), /APP_BACKEND_PORTS/);
  }
  assert.throws(() => parseBackendPorts({}), /APP_BACKEND_PORTS must list ports/);
});

test("proxy round-robins both APIs, polls health, and preserves host and bodies", async () => {
  const a = await startStub("a");
  const b = await startStub("b");
  const proxy = createDevApiProxy({
    ports: [a.port, b.port],
    healthIntervalMs: 20,
    healthTimeoutMs: 500,
  });
  const proxyPort = await proxy.start();
  try {
    await proxy.checkHealth();
    await waitFor(
      () => a.state.healthHits >= 2 && b.state.healthHits >= 2,
      "real health polling of both APIs",
    );
    const ids = [];
    for (let index = 0; index < 4; index += 1) {
      const response = await request(proxyPort, "/api/v1/probe", {
        headers: { host: "127.0.0.1:3000", origin: "http://127.0.0.1:3000" },
      });
      assert.equal(response.status, 200);
      assert.equal(response.json.host, "127.0.0.1:3000");
      ids.push(response.json.id);
    }
    assert.deepEqual(ids, ["a", "b", "a", "b"]);

    const posts = [];
    for (const value of [1, 2]) {
      const body = JSON.stringify({ value });
      const response = await request(proxyPort, "/api/v1/post", {
        method: "POST",
        headers: { "content-type": "application/json" },
        body,
      });
      assert.equal(response.status, 200);
      assert.equal(response.json.method, "POST");
      assert.equal(response.json.body, body);
      posts.push(response.json.id);
    }
    assert.deepEqual(posts, ["a", "b"]);
    assert.ok(a.state.hosts.every((host) => host === "127.0.0.1:3000"));
    assert.ok(b.state.hosts.every((host) => host === "127.0.0.1:3000"));
  } finally {
    await proxy.close();
    await a.close();
    await b.close();
  }
});

test("proxy fails over to the healthy API and recovers when the failed API returns", async () => {
  const a = await startStub("a");
  const b = await startStub("b");
  const proxy = createDevApiProxy({
    ports: [a.port, b.port],
    healthIntervalMs: 25,
    healthTimeoutMs: 300,
  });
  const proxyPort = await proxy.start();
  let replacement;
  try {
    await proxy.checkHealth();
    await a.close();
    a.closed = true;

    const failover = await request(proxyPort, "/api/v1/failover");
    assert.equal(failover.status, 200);
    assert.equal(failover.json.id, "b");
    await waitFor(() => proxy.targets[0].healthy === false, "failed target health state");

    const post = await request(proxyPort, "/api/v1/post", {
      method: "POST",
      headers: { "content-type": "application/json" },
      body: JSON.stringify({ retry: true }),
    });
    assert.equal(post.status, 200);
    assert.equal(post.json.id, "b");
    assert.equal(JSON.parse(post.json.body).retry, true);

    replacement = await startStub("a", { port: a.port });
    await waitFor(async () => {
      await proxy.checkHealth();
      return proxy.targets[0].healthy === true && proxy.targets[1].healthy === true;
    }, "recovered API health");
    const ids = [];
    for (let index = 0; index < 2; index += 1) {
      const response = await request(proxyPort, "/api/v1/recovered");
      assert.equal(response.status, 200);
      ids.push(response.json.id);
    }
    assert.deepEqual(ids.sort(), ["a", "b"]);
    assert.ok(replacement.state.requests > 0);
  } finally {
    await proxy.close();
    await b.close();
    if (!a.closed) await a.close();
    if (replacement) await replacement.close();
  }
});

test("proxy skips unhealthy APIs and returns 502 when all are down", async () => {
  const a = await startStub("a", { healthStatus: 503 });
  const b = await startStub("b");
  const proxy = createDevApiProxy({
    ports: [a.port, b.port],
    healthIntervalMs: 50,
    healthTimeoutMs: 300,
  });
  const proxyPort = await proxy.start();
  try {
    await proxy.checkHealth();
    assert.equal(proxy.targets[0].healthy, false);
    assert.equal(proxy.targets[1].healthy, true);
    for (let index = 0; index < 2; index += 1) {
      const response = await request(proxyPort, "/api/v1/only-b");
      assert.equal(response.status, 200);
      assert.equal(response.json.id, "b");
    }

    await a.close();
    a.closed = true;
    await b.close();
    b.closed = true;
    await proxy.checkHealth();
    assert.equal(proxy.targets[1].healthy, false);
    const down = await request(proxyPort, "/api/v1/down");
    assert.equal(down.status, 502);
  } finally {
    await proxy.close();
    if (!a.closed) await a.close();
    if (!b.closed) await b.close();
  }
});

test("proxy fails over an upstream 503 for an idempotent request", async () => {
  const a = await startStub("a", { failPath: "/unavailable" });
  const b = await startStub("b");
  const proxy = createDevApiProxy({
    ports: [a.port, b.port],
    healthIntervalMs: 5000,
    healthTimeoutMs: 300,
  });
  const proxyPort = await proxy.start();
  try {
    const response = await request(proxyPort, "/unavailable");
    assert.equal(response.status, 200);
    assert.equal(response.json.id, "b");
    assert.equal(proxy.targets[0].healthy, false);
  } finally {
    await proxy.close();
    await a.close();
    await b.close();
  }
});

test("closing the proxy stops polling and releases its listen port", async () => {
  const a = await startStub("a");
  const proxy = createDevApiProxy({ ports: [a.port], healthIntervalMs: 15, healthTimeoutMs: 300 });
  const proxyPort = await proxy.start();
  await proxy.checkHealth();
  const hits = a.state.healthHits;
  await proxy.close();
  await delay(80);
  assert.ok(a.state.healthHits <= hits + 1);
  assert.equal(await portAvailable(proxyPort), true);
  await a.close();
});

test("a lost response never replays a submitted write on the second API", async () => {
  const a = await startStub("a", { disconnectAfterWrite: true });
  const b = await startStub("b");
  const proxy = createDevApiProxy({ ports: [a.port, b.port] });
  const port = await proxy.start();
  try {
    const response = await request(port, "/api/v1/write", { method: "POST", body: "once" });
    assert.equal(response.status, 502);
    assert.equal(a.state.requests, 1);
    assert.equal(b.state.requests, 0);
  } finally {
    await proxy.close();
    await a.close();
    await b.close();
  }
});

for (const phase of ["before headers", "after first frame"]) {
  test(`closing the SSE client ${phase} cancels the upstream request`, async () => {
    let stream;
    const server = createServer((req, res) => {
      if (req.url === "/readyz") return res.end();
      stream = res;
      if (phase === "after first frame") {
        res.writeHead(200, { "Content-Type": "text/event-stream" });
        res.write(": heartbeat\n\n");
      }
    });
    await new Promise((ready) => server.listen(0, "127.0.0.1", ready));
    const proxy = createDevApiProxy({ ports: [server.address().port] });
    const port = await proxy.start();
    let received = false;
    const client = httpRequest({
      host: "127.0.0.1",
      port,
      path: "/api/v1/qa/sessions/example/events",
      headers: { Accept: "text/event-stream" },
    });
    client.on("error", (error) => assert.equal(error.code, "ECONNRESET"));
    client.on("response", (res) => res.on("data", () => (received = true)));
    client.end();
    try {
      await waitFor(() => (phase === "before headers" ? stream : received), phase);
      client.destroy();
      await waitFor(() => stream.destroyed, "upstream SSE cancellation");
      assert.equal(proxy.targets[0].healthy, true);
    } finally {
      client.destroy();
      stream?.destroy();
      await proxy.close();
      await new Promise((done) => server.close(done));
    }
  });
}
