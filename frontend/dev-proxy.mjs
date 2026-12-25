import { createServer, request as httpRequest } from "node:http";

const defaultHealthIntervalMs = 500;
const defaultHealthTimeoutMs = 1000;
const maxBufferedBodyBytes = 1024 * 1024;
const failoverStatusCodes = new Set([502, 503, 504]);

function integerPort(name, value) {
  if (typeof value !== "string" || !/^\d+$/.test(value.trim())) {
    throw new Error(`${name} must be an integer from 1 to 65535`);
  }
  const port = Number(value.trim());
  if (!Number.isInteger(port) || port < 1 || port > 65535) {
    throw new Error(`${name} must be an integer from 1 to 65535`);
  }
  return port;
}

export function parseBackendPorts(env = process.env) {
  if (env.APP_BACKEND_PORTS !== undefined) {
    const raw = env.APP_BACKEND_PORTS;
    if (typeof raw !== "string" || !raw.trim()) {
      throw new Error("APP_BACKEND_PORTS must list ports from 1 to 65535");
    }
    const ports = raw.split(",").map((entry) => {
      if (!entry.trim()) {
        throw new Error("APP_BACKEND_PORTS must list ports from 1 to 65535");
      }
      return integerPort("APP_BACKEND_PORTS", entry);
    });
    if (new Set(ports).size !== ports.length) {
      throw new Error("APP_BACKEND_PORTS must not repeat a port");
    }
    return ports;
  }
  return [integerPort("APP_BACKEND_PORT", env.APP_BACKEND_PORT)];
}

function requestHeaders(req) {
  const headers = { ...req.headers };
  delete headers.connection;
  delete headers["keep-alive"];
  headers.connection = "close";
  return headers;
}

function responseHeaders(response) {
  const headers = { ...response.headers };
  delete headers.connection;
  delete headers["keep-alive"];
  delete headers["transfer-encoding"];
  return headers;
}

function contentLength(req) {
  const header = req.headers["content-length"];
  if (header === undefined) return undefined;
  const value = Number(header);
  return Number.isSafeInteger(value) && value >= 0 ? value : undefined;
}

function collectBody(req, limit) {
  return new Promise((resolve, reject) => {
    const chunks = [];
    let size = 0;
    req.on("data", (chunk) => {
      size += chunk.length;
      if (size > limit) {
        reject(new Error("Request body too large"));
        req.destroy();
        return;
      }
      chunks.push(chunk);
    });
    req.on("end", () => resolve(Buffer.concat(chunks)));
    req.on("error", reject);
    req.on("aborted", () => reject(new Error("Request aborted")));
  });
}

function idempotentMethod(method) {
  return method === "GET" || method === "HEAD" || method === "OPTIONS";
}

function proxyAttempt(host, req, res, target, body, buffered) {
  return new Promise((resolve) => {
    let settled = false;
    let responded = false;
    let requestBodyStarted = false;
    let upstreamRequest;
    const settle = (result) => {
      if (settled) return;
      settled = true;
      resolve(result);
    };
    const onAborted = () => {
      upstreamRequest?.destroy();
      if (!responded) settle({ outcome: "cancelled" });
    };
    req.once("aborted", onAborted);
    // A GET can be fully received while the client is still waiting for the first SSE frame.
    res.once("close", () => {
      if (!res.writableFinished) onAborted();
    });

    upstreamRequest = httpRequest(
      {
        host,
        port: target.port,
        method: req.method,
        path: req.url,
        headers: requestHeaders(req),
        agent: false,
      },
      (response) => {
        responded = true;
        if (
          failoverStatusCodes.has(response.statusCode ?? 0) &&
          idempotentMethod(req.method ?? "GET") &&
          buffered
        ) {
          response.resume();
          response.on("end", () => settle({ outcome: "error", canRetry: true }));
          response.on("error", () => settle({ outcome: "error", canRetry: true }));
          return;
        }
        if (res.destroyed) {
          response.destroy();
          settle({ outcome: "cancelled" });
          return;
        }
        res.writeHead(response.statusCode ?? 502, responseHeaders(response));
        response.pipe(res);
        response.on("error", () => res.destroy());
        settle({ outcome: "response" });
      },
    );

    upstreamRequest.on("error", (error) => {
      if (responded) {
        if (!res.writableEnded) res.destroy(error);
        return;
      }
      // A broken response can follow a committed write. Only retry writes before connecting.
      const canRetry =
        (buffered && idempotentMethod(req.method)) ||
        (error.code === "ECONNREFUSED" && !requestBodyStarted);
      settle({ outcome: "error", error, canRetry });
    });

    if (buffered) {
      upstreamRequest.end(body);
    } else {
      const startStreaming = () => {
        if (requestBodyStarted || settled || upstreamRequest.destroyed) return;
        requestBodyStarted = true;
        req.pipe(upstreamRequest);
      };
      upstreamRequest.on("socket", (socket) => {
        if (socket.connecting) socket.once("connect", startStreaming);
        else startStreaming();
      });
    }
  });
}

function createHealthMonitor(targets, host, healthPath, healthTimeoutMs) {
  let closed = false;
  let checking;
  const activeProbes = new Set();
  function probeTarget(target) {
    return new Promise((resolve) => {
      let settled = false;
      let probe;
      const finish = (ok) => {
        if (settled) return;
        settled = true;
        activeProbes.delete(probe);
        resolve(ok);
      };
      try {
        probe = httpRequest(
          {
            host,
            port: target.port,
            path: healthPath,
            method: "GET",
            headers: { host: `${host}:${target.port}`, connection: "close" },
            agent: false,
            timeout: healthTimeoutMs,
          },
          (response) => {
            response.resume();
            response.on("end", () => {
              finish((response.statusCode ?? 0) >= 200 && (response.statusCode ?? 0) < 300);
            });
            response.on("error", () => finish(false));
            response.on("close", () => finish(false));
          },
        );
      } catch {
        finish(false);
        return;
      }
      activeProbes.add(probe);
      probe.on("timeout", () => probe.destroy());
      probe.on("error", () => finish(false));
      probe.end();
    });
  }

  async function checkHealth() {
    if (closed) return targets.map((target) => target.healthy);
    if (!checking) {
      checking = Promise.all(targets.map(probeTarget))
        .then((results) => {
          if (!closed) results.forEach((up, index) => (targets[index].healthy = up));
          return results;
        })
        .finally(() => {
          checking = undefined;
        });
    }
    return checking;
  }

  return {
    checkHealth,
    stop() {
      closed = true;
      for (const probe of activeProbes) probe.destroy();
      activeProbes.clear();
    },
  };
}

function failProxyResponse(res) {
  if (res.destroyed) return;
  if (!res.headersSent) {
    res.writeHead(502, { "Content-Type": "text/plain; charset=utf-8" });
    res.end("Bad Gateway\n");
  } else if (!res.writableEnded) {
    res.destroy();
  }
}

function createRequestHandler(host, targets) {
  let nextIndex = 0;
  function selectCandidates() {
    const ordered = [];
    for (let offset = 0; offset < targets.length; offset += 1) {
      ordered.push(targets[(nextIndex + offset) % targets.length]);
    }
    const healthy = ordered.filter((target) => target.healthy);
    return healthy.length ? healthy : ordered;
  }

  return async function proxyRequest(req, res) {
    const method = req.method;
    let body;
    let buffered;
    const length = contentLength(req);
    if (idempotentMethod(method) || length === 0) {
      buffered = true;
      body = Buffer.alloc(0);
      req.resume();
    } else if (length !== undefined && length <= maxBufferedBodyBytes) {
      try {
        body = await collectBody(req, maxBufferedBodyBytes);
        buffered = true;
      } catch {
        if (!res.headersSent) {
          res.writeHead(413, { "Content-Type": "text/plain; charset=utf-8" });
        }
        res.end("Request body too large\n");
        return;
      }
    } else {
      buffered = false;
    }

    const candidates = selectCandidates();
    for (const target of candidates) {
      if (res.headersSent || res.destroyed) return;
      nextIndex = (target.index + 1) % targets.length;
      const result = await proxyAttempt(host, req, res, target, body, buffered);
      if (result.outcome === "cancelled") return;
      if (result.outcome === "response") {
        target.healthy = true;
        nextIndex = (target.index + 1) % targets.length;
        return;
      }
      target.healthy = false;
      if (!result.canRetry) break;
    }
    failProxyResponse(res);
  };
}

export function createDevApiProxy({
  ports,
  host = "127.0.0.1",
  healthPath = "/readyz",
  healthIntervalMs = defaultHealthIntervalMs,
  healthTimeoutMs = defaultHealthTimeoutMs,
  listenPort = 0,
}) {
  if (!Array.isArray(ports) || ports.length === 0) {
    throw new Error("At least one backend port is required");
  }
  const targets = ports.map((port, index) => ({ index, port, healthy: true }));
  const proxyRequest = createRequestHandler(host, targets);
  let healthTimer;
  let closed = false;
  const { checkHealth, stop } = createHealthMonitor(targets, host, healthPath, healthTimeoutMs);
  const activeSockets = new Set();

  const server = createServer((request, response) => {
    response.on("error", () => response.destroy());
    proxyRequest(request, response).catch(() => {
      if (!response.headersSent) {
        response.writeHead(502, { "Content-Type": "text/plain; charset=utf-8" });
      }
      if (!response.destroyed) response.end("Bad Gateway\n");
    });
  });
  server.on("connection", (socket) => {
    activeSockets.add(socket);
    socket.once("close", () => activeSockets.delete(socket));
  });

  async function start() {
    if (closed) throw new Error("Development API proxy is closed");
    await new Promise((ready, failed) => {
      server.once("error", failed);
      server.listen(listenPort, host, () => {
        server.off("error", failed);
        ready();
      });
    });
    const bound = server.address();
    const boundPort = typeof bound === "object" && bound ? bound.port : listenPort;
    void checkHealth();
    healthTimer = setInterval(() => {
      void checkHealth();
    }, healthIntervalMs);
    healthTimer.unref?.();
    return boundPort;
  }

  async function close() {
    if (closed) return;
    closed = true;
    if (healthTimer) {
      clearInterval(healthTimer);
      healthTimer = undefined;
    }
    stop();
    for (const socket of activeSockets) socket.destroy();
    activeSockets.clear();
    if (server.listening) {
      await new Promise((done) => server.close(done));
    }
  }

  return {
    get port() {
      const bound = server.address();
      return typeof bound === "object" && bound ? bound.port : listenPort;
    },
    targets,
    start,
    close,
    checkHealth,
  };
}
