import { spawn, spawnSync } from "node:child_process";
import { randomUUID } from "node:crypto";
import {
  closeSync,
  existsSync,
  mkdirSync,
  openSync,
  readFileSync,
  realpathSync,
  rmSync,
  writeFileSync,
  writeSync,
} from "node:fs";
import { createServer } from "node:http";
import { join, resolve } from "node:path";
import { fileURLToPath } from "node:url";
import { setTimeout as delay } from "node:timers/promises";
import {
  host,
  logFile,
  readSupervisorSettings,
  root,
  stateDirectory,
  tokenFile,
} from "./config.mjs";
import { controlPort, spaPorts } from "./ports.mjs";

const STOPPED = 3;
const startupTimeout = 60_000;
const logsDirectory = resolve(stateDirectory, "logs");

function address(port, path = "") {
  return `http://${host}:${port}${path}`;
}

function createServices(settings, envFile) {
  const jar = resolve(root, "backend/backend-app/target/backend-app-0.0.1-SNAPSHOT.jar");
  if (!existsSync(jar)) throw new Error("Build the backend with Maven package before starting");

  const java = process.env.JAVA_HOME
    ? join(process.env.JAVA_HOME, "bin", process.platform === "win32" ? "java.exe" : "java")
    : "java";
  const backendEnvironment = { ...process.env };
  delete backendEnvironment.DATABASE_OWNER_USERNAME;
  delete backendEnvironment.DATABASE_OWNER_PASSWORD;
  delete backendEnvironment.APP_ROLE;
  delete backendEnvironment.APP_BACKEND_PORT;
  const apiPorts = settings.instances
    .filter(({ role }) => role === "api")
    .map(({ port }) => port);
  const backendServices = settings.instances.map(({ name, role, instance, port }) => ({
    name,
    role,
    instance,
    port,
    cwd: root,
    command: java,
    args: [
      "-jar",
      jar,
      envFile,
      `--server.address=${host}`,
      `--server.port=${port}`,
      `--project2.instance=${name}`,
    ],
    path: "/readyz",
    // APP_ROLE is read by Spring conditional beans; APP_BACKEND_PORT is per process.
    env: {
      ...backendEnvironment,
      APP_ROLE: role,
      APP_BACKEND_PORT: String(port),
    },
  }));
  const spaEnvironment = { ...process.env };
  delete spaEnvironment.APP_ROLE;
  delete spaEnvironment.APP_BACKEND_PORTS;
  const spaServices = Object.entries(spaPorts).map(([name, port]) => ({
    name,
    cwd: resolve(root, "frontend/apps", name),
    command: process.execPath,
    args: [resolve(root, "frontend/dev.mjs")],
    port,
    path: "/",
    env: {
      ...spaEnvironment,
      PROJECT2_DEV_HOST: host,
      PROJECT2_DEV_PORT: String(port),
      APP_BACKEND_PORT: String(apiPorts[0]),
      APP_BACKEND_PORTS: apiPorts.join(","),
    },
  }));
  return [...backendServices, ...spaServices];
}

function createLogManager(background) {
  mkdirSync(logsDirectory, { recursive: true, mode: 0o700 });
  const aggregateFd = background ? openSync(logFile, "w", 0o600) : undefined;
  const entries = new Map();
  let closed = false;

  function emit(entry, stream, text) {
    if (!text) return;
    if (aggregateFd !== undefined) writeSync(aggregateFd, text);
    else (stream === "stderr" ? process.stderr : process.stdout).write(text);
    if (entry) writeSync(entry.fd, text);
  }

  function writeChunk(name, stream, chunk) {
    if (closed) return;
    const entry = entries.get(name);
    if (!entry || entry.closed) return;
    const lines = (entry.partial[stream] + chunk).split(/\r?\n/);
    entry.partial[stream] = lines.pop() ?? "";
    if (!lines.length) return;
    emit(entry, stream, lines.map((line) => `[${name}] ${line}\n`).join(""));
  }

  function attach(name, child) {
    const fd = openSync(resolve(logsDirectory, `${name}.log`), "a", 0o600);
    entries.set(name, { fd, closed: false, partial: { stdout: "", stderr: "" } });
    for (const stream of ["stdout", "stderr"]) {
      const source = child[stream];
      if (!source) continue;
      source.setEncoding("utf8");
      source.on("data", (chunk) => writeChunk(name, stream, chunk));
    }
  }

  function flushChild(name, remove = false) {
    if (closed) return;
    const entry = entries.get(name);
    if (!entry || entry.closed) return;
    for (const stream of ["stdout", "stderr"]) {
      const partial = entry.partial[stream];
      if (!partial) continue;
      entry.partial[stream] = "";
      emit(entry, stream, `[${name}] ${partial}\n`);
    }
    if (remove) {
      closeSync(entry.fd);
      entry.closed = true;
      entries.delete(name);
    }
  }

  function message(text, stream = "stdout") {
    if (closed) return;
    const output = text.endsWith("\n") ? text : `${text}\n`;
    if (aggregateFd !== undefined) writeSync(aggregateFd, output);
    else (stream === "stderr" ? process.stderr : process.stdout).write(output);
  }

  function close() {
    if (closed) return;
    for (const name of [...entries.keys()]) flushChild(name, true);
    if (aggregateFd !== undefined) closeSync(aggregateFd);
    closed = true;
  }

  return { attach, flushChild, message, close };
}

function childAlive(child) {
  return Boolean(child.pid && child.exitCode === null && child.signalCode === null);
}

function processGroupAlive(pid) {
  if (process.platform === "win32" || !pid) return false;
  try {
    process.kill(-pid, 0);
    return true;
  } catch (error) {
    return error.code === "EPERM";
  }
}

function signalGroup(service, signal) {
  const { child } = service;
  if (process.platform === "win32") {
    if (childAlive(child)) {
      try {
        child.kill(signal);
      } catch {
        // The process may already have exited.
      }
    }
    return;
  }
  if (!child.pid) return;
  try {
    process.kill(-child.pid, signal);
  } catch (error) {
    if (error.code !== "ESRCH") {
      try {
        child.kill(signal);
      } catch {
        // The process may already have exited.
      }
    }
  }
}

function killTreeWindows(service) {
  const pid = service.child.pid;
  if (!pid) return;
  spawnSync("taskkill", ["/pid", String(pid), "/T", "/F"], {
    stdio: "ignore",
    windowsHide: true,
  });
}

async function verifyAvailable(port) {
  const probe = createServer();
  await listen(probe, port);
  await new Promise((done) => probe.close(done));
}

async function remainingServices(services) {
  const remaining = [];
  for (const service of services) {
    if (childAlive(service.child) || processGroupAlive(service.child.pid)) {
      remaining.push(service);
      continue;
    }
    try {
      await verifyAvailable(service.port);
    } catch {
      remaining.push(service);
    }
  }
  return remaining;
}

async function stopServices(services) {
  if (!services.length) return;
  if (process.platform === "win32") {
    for (const service of services) killTreeWindows(service);
    const deadline = Date.now() + 5_000;
    while (Date.now() < deadline) {
      const remaining = await remainingServices(services);
      if (!remaining.length) return;
      await delay(100);
    }
  } else {
    for (const signal of ["SIGTERM", "SIGKILL"]) {
      for (const service of services) signalGroup(service, signal);
      const deadline = Date.now() + (signal === "SIGTERM" ? 32_000 : 3_000);
      while (Date.now() < deadline) {
        const remaining = await remainingServices(services);
        if (!remaining.length) return;
        await delay(100);
      }
    }
  }
  const remaining = await remainingServices(services);
  if (remaining.length) {
    throw new Error(
      `Could not confirm development services stopped: ${remaining.map(({ name }) => name).join(", ")}`,
    );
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

async function supervise(settings, envFile, background) {
  const token = randomUUID();
  const services = [];
  let state = "starting";
  let stopRequested = false;
  let failure;
  let logManager;
  const server = createServer((request, response) => {
    if (request.url !== "/control" || request.headers.authorization !== `Bearer ${token}`) {
      response.writeHead(404).end();
      return;
    }
    if (request.method === "POST") stopRequested = true;
    response.writeHead(200, { "Content-Type": "application/json" });
    response.end(
      JSON.stringify({
        state,
        pid: process.pid,
        services: services.map(({ name, role, instance, port, child }) => ({
          name,
          ...(role ? { role, instance } : {}),
          port,
          pid: child.pid ?? null,
        })),
      }),
    );
  });

  mkdirSync(stateDirectory, { recursive: true, mode: 0o700 });
  try {
    writeFileSync(tokenFile, JSON.stringify({ token, controlPort }), {
      flag: "wx",
      mode: 0o600,
    });
  } catch (error) {
    if (error.code !== "EEXIST") throw error;
    if (await control()) throw new Error("Development services are already started");
    throw new Error(
      `Development state is locked: ${tokenFile}. Check the supervisor before clearing the file`,
    );
  }
  const onSignal = () => {
    stopRequested = true;
  };
  const signals = process.platform === "win32" ? ["SIGTERM", "SIGINT"] : ["SIGTERM", "SIGINT", "SIGHUP"];
  for (const signal of signals) process.on(signal, onSignal);
  try {
    logManager = createLogManager(background);
    await listen(server, controlPort);
    const plannedServices = createServices(settings, envFile);
    await Promise.all(plannedServices.map(({ port }) => verifyAvailable(port)));
    function launch(app) {
      if (stopRequested || failure) return;
      const child = spawn(app.command, app.args, {
        cwd: app.cwd,
        env: app.env,
        stdio: ["ignore", "pipe", "pipe"],
        windowsHide: true,
        detached: process.platform !== "win32",
      });
      const existing = services.find((service) => service.name === app.name);
      if (existing) existing.child = child;
      else services.push({ ...app, child });
      logManager.attach(app.name, child);
      child.once("error", (error) => {
        failure ??= new Error(`${app.name} failed to start: ${error.message}`);
      });
      child.once("close", (code, signal) => {
        logManager.flushChild(app.name, true);
        if (!stopRequested && state === "running" && app.role) {
          if (processGroupAlive(child.pid)) signalGroup({ child }, "SIGTERM");
          logManager.message(`${app.name} exited (${code ?? signal}), restarting in 2s`, "stderr");
          setTimeout(() => launch(app), 2000).unref();
          return;
        }
        if (!stopRequested) failure ??= new Error(`${app.name} exited (${code ?? signal})`);
      });
    }
    plannedServices.forEach(launch);
    const deadline = Date.now() + startupTimeout;
    while (!stopRequested && !failure && Date.now() < deadline) {
      if ((await Promise.all(plannedServices.map(healthy))).every(Boolean)) {
        state = "running";
        for (const service of plannedServices) {
          logManager.message(`${service.name} ${address(service.port, service.path)}`);
        }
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
    if (background && logManager) logManager.message(error.message, "stderr");
    throw error;
  } finally {
    state = "stopping";
    stopRequested = true;
    try {
      await stopServices(services);
      if (server.listening) {
        server.closeAllConnections();
        await new Promise((done) => server.close(done));
      }
      rmSync(tokenFile, { force: true });
    } catch (error) {
      if (background && logManager) logManager.message(error.message, "stderr");
      if (server.listening) {
        server.closeAllConnections();
        await new Promise((done) => server.close(done));
      }
      for (const { child } of services) child.unref();
      throw error;
    } finally {
      logManager?.close();
      for (const signal of signals) process.off(signal, onSignal);
    }
  }
}

async function terminateBackgroundSupervisor(child) {
  if (!child.pid || !childAlive(child)) return;
  if (process.platform === "win32") {
    spawnSync("taskkill", ["/pid", String(child.pid), "/T", "/F"], {
      stdio: "ignore",
      windowsHide: true,
    });
    return;
  }
  try {
    process.kill(-child.pid, "SIGKILL");
  } catch {
    try {
      child.kill("SIGKILL");
    } catch {
      // The process may already have exited.
    }
  }
}

async function startDaemon(envFile) {
  if (await control()) throw new Error("Development services are already started");
  const child = spawn(process.execPath, [fileURLToPath(import.meta.url), "background", envFile], {
    cwd: root,
    detached: true,
    windowsHide: true,
    stdio: "ignore",
  });
  let error;
  child.once("error", (cause) => {
    error = cause;
  });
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
  const result = await control();
  if (result?.pid === child.pid) {
    await control("POST");
    const stopDeadline = Date.now() + 40_000;
    while (
      child.exitCode === null &&
      child.signalCode === null &&
      Date.now() < stopDeadline
    ) {
      await delay(100);
    }
  }
  await terminateBackgroundSupervisor(child);
  child.unref();
  throw new Error(`Development services failed to start. See ${logFile}`, { cause: error });
}

async function run(action, ...args) {
  if (!["dev", "background", "start", "status", "stop"].includes(action)) {
    throw new Error(
      "Usage: dev --env-file=<path> or daemon start --env-file=<path> | status | stop",
    );
  }
  if (["dev", "background", "start"].includes(action)) {
    const prefix = "--env-file=";
    const file = args[0]?.startsWith(prefix) ? args[0].slice(prefix.length) : "";
    if (args.length !== 1 || !file.trim()) throw new Error("Specify --env-file=<path>");
    const envPath = resolve(file);
    const settings = readSupervisorSettings(envPath);
    const envFile = prefix + envPath;
    if (action === "start") return startDaemon(envFile);
    return supervise(settings, envFile, action === "background");
  }
  if (args.length) throw new Error(`daemon ${action} takes no arguments`);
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
    for (const service of result.services ?? []) {
      console.log(`${service.name} port=${service.port} pid=${service.pid ?? "-"}`);
    }
    return;
  }
  const deadline = Date.now() + 40_000;
  while (Date.now() < deadline) {
    if (!existsSync(tokenFile)) {
      console.log("Development services stopped");
      return;
    }
    await delay(200);
  }
  throw new Error(`Could not confirm development services stopped. See ${logFile}`);
}

function isEntryPoint() {
  if (!process.argv[1]) return false;
  try {
    return realpathSync(process.argv[1]) === realpathSync(fileURLToPath(import.meta.url));
  } catch {
    return resolve(process.argv[1]) === fileURLToPath(import.meta.url);
  }
}

if (isEntryPoint()) {
  run(...process.argv.slice(2)).catch((error) => {
    console.error(error.message);
    process.exitCode = 1;
  });
}

export { createServices };
