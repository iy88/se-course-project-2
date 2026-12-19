import { spawn } from "node:child_process";
import { randomUUID } from "node:crypto";
import {
  closeSync,
  existsSync,
  mkdirSync,
  openSync,
  readFileSync,
  rmSync,
  writeFileSync,
} from "node:fs";
import { createServer } from "node:http";
import { resolve, join } from "node:path";
import { fileURLToPath } from "node:url";
import { setTimeout as delay } from "node:timers/promises";
import {
  controlPort,
  host,
  logFile,
  readBackendPort,
  root,
  spaPorts,
  stateDirectory,
  tokenFile,
} from "./config.mjs";

const STOPPED = 3;
const startupTimeout = 60_000;

function address(port, path = "") {
  return `http://${host}:${port}${path}`;
}

function services(envFile, backendPort) {
  const jar = resolve(root, "backend/backend-app/target/backend-app-0.0.1-SNAPSHOT.jar");
  if (!existsSync(jar)) throw new Error("Build the backend with Maven package before starting");

  const java = process.env.JAVA_HOME
    ? join(process.env.JAVA_HOME, "bin", process.platform === "win32" ? "java.exe" : "java")
    : "java";
  const backendEnvironment = { ...process.env };
  delete backendEnvironment.DATABASE_OWNER_USERNAME;
  delete backendEnvironment.DATABASE_OWNER_PASSWORD;
  return [
    {
      name: "backend",
      cwd: root,
      command: java,
      args: ["-jar", jar, envFile, `--server.address=${host}`, `--server.port=${backendPort}`],
      port: backendPort,
      path: "/actuator/health",
      env: backendEnvironment,
    },
    ...Object.entries(spaPorts).map(([name, port]) => ({
      name,
      cwd: resolve(root, "frontend/apps", name),
      command: process.execPath,
      args: [resolve(root, "frontend/dev.mjs")],
      port,
      path: "/",
      env: {
        ...process.env,
        PROJECT2_DEV_HOST: host,
        PROJECT2_DEV_PORT: String(port),
        APP_BACKEND_PORT: String(backendPort),
      },
    })),
  ];
}

async function stopServices(children) {
  for (const signal of ["SIGTERM", "SIGKILL"]) {
    for (const { child } of children) {
      if (child.pid && child.exitCode === null && child.signalCode === null) child.kill(signal);
    }
    const deadline = Date.now() + 2_000;
    while (true) {
      const pending = await Promise.all(
        children.map(async ({ child, port, name }) => {
          if (child.pid && child.exitCode === null && child.signalCode === null) return name;
          try {
            await verifyAvailable(port);
          } catch {
            return name;
          }
        }),
      );
      const remaining = pending.filter(Boolean);
      if (!remaining.length) return;
      if (Date.now() >= deadline) {
        if (signal === "SIGTERM") break;
        throw new Error(`Could not confirm development services stopped: ${remaining.join(", ")}`);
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

async function supervise(envFile, backendPort, background) {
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
  process.on("SIGTERM", onSignal);
  process.on("SIGINT", onSignal);
  try {
    if (background) log = openSync(logFile, "w", 0o600);
    await listen(server, controlPort);
    const apps = services(envFile, backendPort);
    await Promise.all(apps.map(({ port }) => verifyAvailable(port)));
    for (const app of apps) {
      if (stopRequested) break;
      const child = spawn(app.command, app.args, {
        cwd: app.cwd,
        env: app.env,
        stdio: ["ignore", log ?? "inherit", log ?? "inherit"],
        windowsHide: true,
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
  if ((await control())?.pid === child.pid) await control("POST");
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
    const backendPort = readBackendPort(envPath);
    if ([...Object.values(spaPorts), controlPort].includes(backendPort)) {
      throw new Error("APP_BACKEND_PORT conflicts with a local development port (3000–3002)");
    }
    const envFile = prefix + envPath;
    if (action === "start") return startDaemon(envFile);
    return supervise(envFile, backendPort, action === "background");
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

run(...process.argv.slice(2)).catch((error) => {
  console.error(error.message);
  process.exitCode = 1;
});
