import { spawn, spawnSync } from "node:child_process";
import { randomUUID } from "node:crypto";
import {
  closeSync, existsSync, mkdirSync, openSync, readFileSync, rmSync, writeFileSync,
} from "node:fs";
import { createServer } from "node:http";
import { resolve, join } from "node:path";
import { fileURLToPath } from "node:url";
import { setTimeout as delay } from "node:timers/promises";
import { host, loadConfig, logFile, root, stateDirectory, tokenFile } from "./config.mjs";

const STOPPED = 3;
const startupTimeout = 60_000;

function address(port, path = "") {
  return `http://${host}:${port}${path}`;
}

function services(ports) {
  const jar = resolve(root, "backend/backend-app/target/backend-app-0.0.1-SNAPSHOT.jar");
  if (!existsSync(jar)) throw new Error("Build the backend with Maven package before starting");

  const java = process.env.JAVA_HOME
    ? join(process.env.JAVA_HOME, "bin", process.platform === "win32" ? "java.exe" : "java")
    : "java";
  const applications = [
    ["user-web", ports.user, "/"],
    ["admin-web", ports.admin, "/"],
  ];
  return [
    {
      name: "backend", cwd: root, command: java,
      args: ["-jar", jar, `--server.address=${host}`],
      port: ports.backend, path: "/actuator/health",
      env: { ...ports.backendEnvironment, PROJECT2_BACKEND_PORT: String(ports.backend) },
    },
    ...applications.map(([name, port, path]) => ({
      name, cwd: resolve(root, "frontend/apps", name), command: process.execPath,
      args: ["--run", "dev"], port, path, processTree: true,
      env: { ...process.env, PROJECT2_BACKEND_PORT: String(ports.backend) },
    })),
  ];
}

function stopChild({ child, processTree }, signal) {
  if (!child.pid) return;
  if (!processTree) {
    if (child.exitCode === null && child.signalCode === null) child.kill(signal);
  } else if (process.platform === "win32") {
    if (child.exitCode !== null || child.signalCode !== null) return;
    const result = spawnSync("taskkill.exe", ["/PID", String(child.pid), "/T", "/F"], {
      windowsHide: true, encoding: "utf8", timeout: 1_000,
    });
    if (result.status !== 0) {
      return result.error?.message ?? (result.stderr.trim() || `taskkill exited (${result.status})`);
    }
  } else {
    try {
      process.kill(-child.pid, signal);
    } catch (error) {
      if (error.code !== "ESRCH") throw error;
    }
  }
}

async function stopServices(children) {
  const failures = new Map();
  for (const signal of ["SIGTERM", "SIGKILL"]) {
    for (const service of children) {
      const error = stopChild(service, signal);
      if (error) failures.set(service.name, error);
    }
    const deadline = Date.now() + 2_000;
    while (true) {
      const pending = await Promise.all(children.map(async ({ child, port, name }) => {
        if (child.pid && child.exitCode === null && child.signalCode === null) return name;
        try {
          await verifyAvailable(port);
        } catch {
          return name;
        }
      }));
      const remaining = pending.filter(Boolean);
      if (!remaining.length) return;
      if (Date.now() >= deadline) {
        if (signal === "SIGTERM") break;
        const details = remaining.map((name) => failures.has(name) ? `${name} (${failures.get(name)})` : name);
        throw new Error(`Could not confirm development services stopped: ${details.join(", ")}`);
      }
      await delay(100);
    }
  }
}

async function control(method = "GET") {
  try {
    const { token, controlPort: port } = JSON.parse(readFileSync(tokenFile, "utf8"));
    if (!/^[a-f0-9-]{36}$/.test(token) || !Number.isInteger(port) || port < 1 || port > 65535) {
      return null;
    }
    const response = await fetch(address(port, "/control"), {
      method,
      headers: { Authorization: `Bearer ${token}` },
      redirect: "error",
      signal: AbortSignal.timeout(500),
    });
    if (response.ok) return await response.json();
  } catch {
    return null;
  }
  return null;
}

function listen(server, port) {
  return new Promise((ready, failed) => {
    server.once("error", (error) => {
      failed(new Error(`Cannot listen on ${host}:${port} (${error.code})`));
    });
    server.listen(port, host, ready);
  });
}

async function verifyAvailable(port) {
  const probe = createServer();
  await listen(probe, port);
  await new Promise((done) => probe.close(done));
}

async function healthy(service) {
  try {
    const response = await fetch(address(service.port, service.path), {
      redirect: "error",
      signal: AbortSignal.timeout(500),
    });
    await response.body?.cancel();
    return response.ok;
  } catch {
    return false;
  }
}

async function supervise(ports, background = false) {
  const token = randomUUID();
  const children = [];
  let state = "starting";
  let stopRequested = false;
  let failure;
  let log;
  const server = createServer((request, response) => {
    if (request.url !== "/control" || request.headers.authorization !== `Bearer ${token}`) {
      response.writeHead(404).end();
      return;
    }
    if (request.method === "POST") stopRequested = true;
    response.writeHead(200, { "Content-Type": "application/json" });
    response.end(JSON.stringify({ state, pid: process.pid }));
  });

  mkdirSync(stateDirectory, { recursive: true, mode: 0o700 });
  try {
    writeFileSync(tokenFile, JSON.stringify({ token, controlPort: ports.control }), {
      flag: "wx", mode: 0o600,
    });
  } catch (error) {
    if (error.code !== "EEXIST") throw error;
    if (await control()) throw new Error("Development services are already started");
    throw new Error(`Development state is locked: ${tokenFile}. Check the supervisor before clearing the file`);
  }
  const onSignal = () => { stopRequested = true; };
  process.on("SIGTERM", onSignal);
  process.on("SIGINT", onSignal);
  try {
    if (background) log = openSync(logFile, "w", 0o600);
    await listen(server, ports.control);
    const apps = services(ports);
    await Promise.all(apps.map(({ port }) => verifyAvailable(port)));
    for (const app of apps) {
      if (stopRequested) break;
      const child = spawn(app.command, app.args, {
        cwd: app.cwd, env: app.env, stdio: ["ignore", log ?? "inherit", log ?? "inherit"], windowsHide: true,
        detached: app.processTree && process.platform !== "win32",
      });
      child.once("error", (error) => {
        failure ??= new Error(`${app.name} failed to start: ${error.message}`);
      });
      child.once("exit", (code, signal) => {
        if (!stopRequested) failure ??= new Error(`${app.name} exited (${code ?? signal})`);
      });
      children.push({ ...app, child });
    }
    const deadline = Date.now() + startupTimeout;
    while (!stopRequested && !failure && Date.now() < deadline) {
      if ((await Promise.all(apps.map(healthy))).every(Boolean)) {
        state = "running";
        const urls = apps.map((app) => address(app.port, app.path)).join("\n");
        if (log === undefined) console.log(urls);
        else writeFileSync(log, urls + "\n");
        break;
      }
      await delay(200);
    }
    if (state === "starting" && !stopRequested && !failure) {
      failure = new Error("Timed out waiting for development services");
    }
    while (!stopRequested && !failure) await delay(200);
    if (failure) throw failure;
  } catch (error) {
    if (log !== undefined) writeFileSync(log, error.message + "\n");
    throw error;
  } finally {
    state = "stopping";
    stopRequested = true;
    try {
      await stopServices(children);
      server.closeAllConnections();
      await new Promise((done) => server.close(done));
      rmSync(tokenFile, { force: true });
    } catch (error) {
      if (log !== undefined) writeFileSync(log, error.message + "\n");
      server.closeAllConnections();
      await new Promise((done) => server.close(done));
      for (const { child } of children) child.unref();
      throw error;
    } finally {
      if (log !== undefined) closeSync(log);
      process.off("SIGTERM", onSignal);
      process.off("SIGINT", onSignal);
    }
  }
}

async function startDaemon() {
  if (await control()) throw new Error("Development services are already started");
  const child = spawn(process.execPath, [fileURLToPath(import.meta.url), "background"], {
    cwd: root, detached: true, windowsHide: true, stdio: "ignore",
  });
  let error;
  child.once("error", (cause) => { error = cause; });
  const deadline = Date.now() + startupTimeout + 10_000;
  while (!error && child.exitCode === null && child.signalCode === null && Date.now() < deadline) {
    const result = await control();
    if (result?.pid === child.pid && result.state === "running") {
      child.unref();
      console.log(`Development services running. Log: ${logFile}`);
      return;
    }
    await delay(200);
  }
  if ((await control())?.pid === child.pid) await control("POST");
  child.unref();
  throw new Error(`Development services failed to start. See ${logFile}`, { cause: error });
}

async function run(action) {
  if (!["dev", "background", "start", "status", "stop"].includes(action)) {
    throw new Error("Usage: dev or daemon {start|status|stop}");
  }
  if (action === "dev" || action === "background") return supervise(loadConfig(), action === "background");
  if (action === "start") {
    loadConfig();
    return startDaemon();
  }
  const result = await control(action === "stop" ? "POST" : "GET");
  if (!result) {
    if (existsSync(tokenFile)) {
      throw new Error("Development supervisor is starting or unreachable");
    }
    console.log("Development services are stopped");
    if (action === "status") process.exitCode = STOPPED;
    return;
  }
  if (action === "status") {
    console.log(`Development services are ${result.state} (supervisor ${result.pid})`);
    return;
  }
  const deadline = Date.now() + 10_000;
  while (Date.now() < deadline) {
    if (!existsSync(tokenFile)) {
      console.log("Development services stopped");
      return;
    }
    await delay(200);
  }
  throw new Error(`Could not confirm development services stopped. See ${logFile}`);
}

run(process.argv[2]).catch((error) => {
  console.error(error.message);
  process.exitCode = 1;
});
