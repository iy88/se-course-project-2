import assert from "node:assert/strict";
import { spawn } from "node:child_process";
import {
  chmodSync,
  copyFileSync,
  existsSync,
  mkdirSync,
  mkdtempSync,
  readdirSync,
  readFileSync,
  rmSync,
  writeFileSync,
} from "node:fs";
import { createServer } from "node:http";
import { tmpdir } from "node:os";
import { dirname, join } from "node:path";
import { fileURLToPath } from "node:url";
import test from "node:test";
import { setTimeout as delay } from "node:timers/promises";

const devDirectory = dirname(dirname(fileURLToPath(import.meta.url)));

const fakeJavaSource = `
import { appendFileSync, writeFileSync } from "node:fs";
import { spawn } from "node:child_process";
import { createServer } from "node:http";
import { join } from "node:path";

const role = process.env.APP_ROLE;
const port = Number(process.env.APP_BACKEND_PORT);
const recordDir = process.env.TEST_RECORD_DIR;
const args = process.argv.slice(2);
writeFileSync(
  join(recordDir, "backend-" + role + "-" + port + "-" + process.pid + ".json"),
  JSON.stringify({ kind: "backend", role, port, pid: process.pid, args }),
);
if (process.env.STUB_FAIL_PORT === String(port)) {
  console.error("stub backend failure " + role + " " + port);
  process.exit(1);
}
const grandchild = spawn(process.execPath, ["-e", "setInterval(() => {}, 1000)"], {
  stdio: "ignore",
});
if (process.env.TEST_GRANDCHILD_FILE) {
  appendFileSync(process.env.TEST_GRANDCHILD_FILE, grandchild.pid + "\\n");
}
console.log("stub backend " + role + " listening on " + port);
const server = createServer((request, response) => {
  if (request.url === "/readyz") {
    response.writeHead(200, { "Content-Type": "application/json" });
    response.end(JSON.stringify({ status: "UP" }));
    return;
  }
  response.writeHead(200, { "Content-Type": "application/json" });
  response.end(JSON.stringify({ role, port, pid: process.pid }));
});
server.listen(port, "127.0.0.1");
`;

const spaStubSource = `
import { writeFileSync } from "node:fs";
import { createServer } from "node:http";
import { basename, join } from "node:path";

const name = basename(process.cwd());
const host = process.env.PROJECT2_DEV_HOST;
const port = Number(process.env.PROJECT2_DEV_PORT);
writeFileSync(
  join(process.env.TEST_RECORD_DIR, "spa-" + name + "-" + port + "-" + process.pid + ".json"),
  JSON.stringify({
    kind: "spa",
    name,
    host,
    port,
    pid: process.pid,
    backendPort: process.env.APP_BACKEND_PORT,
    backendPorts: process.env.APP_BACKEND_PORTS,
    appRole: process.env.APP_ROLE ?? null,
  }),
);
console.log("stub spa " + name + " listening on " + port);
createServer((request, response) => {
  response.writeHead(200, { "Content-Type": "text/plain" });
  response.end(name);
}).listen(port, host);
`;

function portAvailable(port) {
  return new Promise((resolve) => {
    const server = createServer();
    server.once("error", () => resolve(false));
    server.listen(port, "127.0.0.1", () => server.close(() => resolve(true)));
  });
}

async function findFreePortBlock(count) {
  for (let start = 18400; start < 40000; start += count + 1) {
    let free = true;
    for (let offset = 0; offset < count; offset += 1) {
      if (!(await portAvailable(start + offset))) {
        free = false;
        break;
      }
    }
    if (free) return start;
  }
  throw new Error("No consecutive free test ports found");
}

async function setupFixture() {
  // Keep all fixture listeners independent of a developer's running services.
  const basePort = await findFreePortBlock(8);
  const spaPorts = { "user-web": basePort + 5, "admin-web": basePort + 6 };
  const root = mkdtempSync(join(tmpdir(), "project2-dev-supervisor-"));
  mkdirSync(join(root, "scripts/dev"), { recursive: true });
  writeFileSync(
    join(root, "scripts/dev/ports.mjs"),
    `export const controlPort = ${basePort + 7};\nexport const spaPorts = ${JSON.stringify(spaPorts)};\n`,
  );
  copyFileSync(join(devDirectory, "config.mjs"), join(root, "scripts/dev/config.mjs"));
  copyFileSync(join(devDirectory, "supervisor.mjs"), join(root, "scripts/dev/supervisor.mjs"));
  mkdirSync(join(root, "backend/backend-app/target"), { recursive: true });
  writeFileSync(
    join(root, "backend/backend-app/target/backend-app-0.0.1-SNAPSHOT.jar"),
    "stub jar",
  );
  mkdirSync(join(root, "frontend/apps/user-web"), { recursive: true });
  mkdirSync(join(root, "frontend/apps/admin-web"), { recursive: true });
  writeFileSync(join(root, "frontend/dev.mjs"), spaStubSource);
  const javaHome = join(root, "fake-java");
  mkdirSync(join(javaHome, "bin"), { recursive: true });
  const javaName = process.platform === "win32" ? "java.exe" : "java";
  const javaPath = join(javaHome, "bin", javaName);
  writeFileSync(javaPath, "#!" + process.execPath + "\n" + fakeJavaSource);
  chmodSync(javaPath, 0o755);
  const recordDir = join(root, "records");
  mkdirSync(recordDir, { recursive: true });
  const grandchildFile = join(root, "grandchildren.txt");
  writeFileSync(grandchildFile, "");
  const envPath = join(root, "fixture.settings");
  return { root, javaHome, recordDir, grandchildFile, envPath, basePort };
}

function baseEnv(fixture, extra = {}) {
  const env = { ...process.env };
  for (const key of [
    "API_INSTANCE_COUNT",
    "WORKER_INSTANCE_COUNT",
    "APP_ROLE",
    "APP_BACKEND_PORT",
    "APP_BACKEND_PORTS",
    "STUB_FAIL_PORT",
  ]) {
    delete env[key];
  }
  return {
    ...env,
    JAVA_HOME: fixture.javaHome,
    TEST_RECORD_DIR: fixture.recordDir,
    TEST_GRANDCHILD_FILE: fixture.grandchildFile,
    ...extra,
  };
}

function runCommand(fixture, env, args, timeoutMs = 30000) {
  return new Promise((resolve, reject) => {
    const child = spawn(
      process.execPath,
      [join(fixture.root, "scripts/dev/supervisor.mjs"), ...args],
      {
        cwd: fixture.root,
        env,
        stdio: ["ignore", "pipe", "pipe"],
        windowsHide: true,
      },
    );
    let stdout = "";
    let stderr = "";
    child.stdout.setEncoding("utf8");
    child.stderr.setEncoding("utf8");
    child.stdout.on("data", (chunk) => (stdout += chunk));
    child.stderr.on("data", (chunk) => (stderr += chunk));
    const timer = setTimeout(() => {
      child.kill("SIGKILL");
      reject(new Error("Command timed out: " + args.join(" ") + "\n" + stdout + stderr));
    }, timeoutMs);
    child.once("error", (error) => {
      clearTimeout(timer);
      reject(error);
    });
    child.once("close", (code, signal) => {
      clearTimeout(timer);
      resolve({ code, signal, stdout, stderr });
    });
  });
}

function readRecords(recordDir) {
  const records = [];
  for (const name of readdirSync(recordDir)) {
    if (!name.endsWith(".json")) continue;
    try {
      records.push(JSON.parse(readFileSync(join(recordDir, name), "utf8")));
    } catch {
      // Ignore a record still being written while polling.
    }
  }
  return records;
}

async function waitFor(predicate, message, timeoutMs = 15000) {
  const deadline = Date.now() + timeoutMs;
  while (Date.now() < deadline) {
    const result = await predicate();
    if (result) return result;
    await delay(50);
  }
  throw new Error("Timed out waiting for " + message);
}

async function waitForRecords(recordDir, count) {
  return waitFor(() => {
    const records = readRecords(recordDir);
    return records.length >= count ? records : null;
  }, count + " service records");
}

function recordedPids(fixture) {
  const records = readRecords(fixture.recordDir);
  const pids = records.map((record) => record.pid);
  const grandchildren = readFileSync(fixture.grandchildFile, "utf8")
    .split(/\r?\n/)
    .filter(Boolean)
    .map(Number);
  return [...pids, ...grandchildren];
}

function pidAlive(pid) {
  try {
    process.kill(pid, 0);
    return true;
  } catch {
    return false;
  }
}

async function assertReaped(fixture, supervisorPid) {
  const pids = recordedPids(fixture);
  if (supervisorPid) pids.push(supervisorPid);
  await waitFor(
    () => pids.every((pid) => !pidAlive(pid)),
    "all stub processes to exit",
  );
}

async function cleanupFixture(fixture) {
  try {
    await runCommand(fixture, baseEnv(fixture), ["stop"], 3000);
  } catch {
    // Best effort cleanup after a failed assertion.
  }
  for (const pid of recordedPids(fixture)) {
    try {
      process.kill(pid, "SIGKILL");
    } catch {
      // Already exited.
    }
  }
  rmSync(fixture.root, { recursive: true, force: true });
}

function backendRecords(records) {
  return records.filter((record) => record.kind === "backend");
}

function spaRecords(records) {
  return records.filter((record) => record.kind === "spa");
}

test("start runs 2+2+1 with identifiable status and stop reaps process trees", async () => {
  const fixture = await setupFixture();
  let supervisorPid;
  try {
    const { basePort } = fixture;
    writeFileSync(
      fixture.envPath,
      "APP_ENV=dev\nAPP_BACKEND_PORT=" + basePort + "\nAPI_INSTANCE_COUNT=2\nWORKER_INSTANCE_COUNT=2\n",
    );
    const started = await runCommand(fixture, baseEnv(fixture), [
      "start",
      "--env-file=" + fixture.envPath,
    ]);
    assert.equal(started.code, 0, started.stderr + started.stdout);
    assert.match(started.stdout, /Development services running/);

    const records = await waitForRecords(fixture.recordDir, 7);
    const backends = backendRecords(records);
    const apis = backends.filter((record) => record.role === "api");
    const workers = backends.filter((record) => record.role === "worker");
    const schedulers = backends.filter((record) => record.role === "scheduler");
    assert.equal(apis.length, 2);
    assert.equal(workers.length, 2);
    assert.equal(schedulers.length, 1);
    assert.deepEqual(
      apis.map((record) => record.port).sort((a, b) => a - b),
      [basePort, basePort + 1],
    );
    assert.deepEqual(
      workers.map((record) => record.port).sort((a, b) => a - b),
      [basePort + 2, basePort + 3],
    );
    assert.deepEqual(
      schedulers.map((record) => record.port),
      [basePort + 4],
    );
    for (const record of backends) {
      const instance = record.port - basePort + 1;
      const expectedName =
        record.role === "api"
          ? "api-" + instance
          : record.role === "worker"
            ? "worker-" + (instance - 2)
            : "scheduler-1";
      assert.ok(record.args.includes("--project2.instance=" + expectedName));
    }
    assert.deepEqual(
      spaRecords(records)
        .map((record) => [
          record.name,
          record.port,
          record.backendPort,
          record.backendPorts,
          record.appRole,
        ])
        .sort(),
      [
        ["admin-web", basePort + 6, String(basePort), basePort + "," + (basePort + 1), null],
        ["user-web", basePort + 5, String(basePort), basePort + "," + (basePort + 1), null],
      ],
    );

    const status = await runCommand(fixture, baseEnv(fixture), ["status"]);
    assert.equal(status.code, 0, status.stderr);
    assert.match(status.stdout, /Development services are running \(supervisor \d+\)/);
    for (const name of ["api-1", "api-2", "worker-1", "worker-2", "scheduler-1"]) {
      assert.match(status.stdout, new RegExp(name + " port="));
    }
    supervisorPid = Number(/supervisor (\d+)/.exec(status.stdout)[1]);

    const duplicate = await runCommand(fixture, baseEnv(fixture), [
      "start",
      "--env-file=" + fixture.envPath,
    ]);
    assert.equal(duplicate.code, 1);
    assert.match(duplicate.stderr, /already started/);

    await waitFor(() => {
      const logPath = join(fixture.root, ".project2/dev.log");
      if (!existsSync(logPath)) return false;
      const log = readFileSync(logPath, "utf8");
      return log.includes("[api-1]") && log.includes("[scheduler-1]");
    }, "identifiable backend logs");
    assert.ok(existsSync(join(fixture.root, ".project2/logs/api-1.log")));
    assert.ok(existsSync(join(fixture.root, ".project2/logs/worker-1.log")));

    process.kill(schedulers[0].pid, "SIGTERM");
    await waitFor(() =>
      backendRecords(readRecords(fixture.recordDir)).some(
        (item) => item.role === "scheduler" && item.pid !== schedulers[0].pid && pidAlive(item.pid),
      ), "scheduler restart");
    assert.ok([...apis, ...workers].every((item) => pidAlive(item.pid)));
    const stopped = await runCommand(fixture, baseEnv(fixture), ["stop"]);
    assert.equal(stopped.code, 0, stopped.stderr);
    assert.match(stopped.stdout, /Development services stopped/);
    assert.equal(existsSync(join(fixture.root, ".project2/control-token")), false);
    await assertReaped(fixture, supervisorPid);
    for (let port = basePort; port <= basePort + 4; port += 1) {
      assert.equal(await portAvailable(port), true, "port " + port + " should be free");
    }
  } finally {
    await cleanupFixture(fixture);
  }
});

test("instance counts can be adjusted through the process environment", async () => {
  const fixture = await setupFixture();
  try {
    const { basePort } = fixture;
    writeFileSync(
      fixture.envPath,
      "APP_ENV=dev\nAPP_BACKEND_PORT=" + basePort + "\nAPI_INSTANCE_COUNT=1\n",
    );
    const started = await runCommand(
      fixture,
      baseEnv(fixture, { WORKER_INSTANCE_COUNT: "2" }),
      ["start", "--env-file=" + fixture.envPath],
    );
    assert.equal(started.code, 0, started.stderr + started.stdout);
    const records = await waitForRecords(fixture.recordDir, 6);
    const backends = backendRecords(records);
    assert.deepEqual(
      backends
        .map((record) => [record.role, record.port])
        .sort((a, b) => a[1] - b[1]),
      [
        ["api", basePort],
        ["worker", basePort + 1],
        ["worker", basePort + 2],
        ["scheduler", basePort + 3],
      ],
    );
    for (const spa of spaRecords(records)) {
      assert.equal(spa.backendPort, String(basePort));
      assert.equal(spa.backendPorts, String(basePort));
    }
    const status = await runCommand(fixture, baseEnv(fixture), ["status"]);
    assert.equal(status.code, 0, status.stderr);
    assert.match(status.stdout, /api-1 port=/);
    assert.doesNotMatch(status.stdout, /api-2/);
    const stopped = await runCommand(fixture, baseEnv(fixture), ["stop"]);
    assert.equal(stopped.code, 0, stopped.stderr);
    await assertReaped(fixture);
  } finally {
    await cleanupFixture(fixture);
  }
});

test("a failed instance exits with an error and reaps every spawned process", async () => {
  const fixture = await setupFixture();
  try {
    const { basePort } = fixture;
    writeFileSync(
      fixture.envPath,
      "APP_ENV=dev\nAPP_BACKEND_PORT=" + basePort + "\nAPI_INSTANCE_COUNT=2\nWORKER_INSTANCE_COUNT=2\n",
    );
    const failed = await runCommand(
      fixture,
      baseEnv(fixture, { STUB_FAIL_PORT: String(basePort + 2) }),
      ["dev", "--env-file=" + fixture.envPath],
    );
    assert.equal(failed.code, 1, failed.stderr);
    assert.match(failed.stderr, /worker-1/);
    assert.equal(existsSync(join(fixture.root, ".project2/control-token")), false);
    await assertReaped(fixture);
    for (let port = basePort; port <= basePort + 4; port += 1) {
      assert.equal(await portAvailable(port), true, "port " + port + " should be free");
    }
  } finally {
    await cleanupFixture(fixture);
  }
});

test("SIGTERM stops foreground services and reaps process trees", async () => {
  const fixture = await setupFixture();
  let foreground;
  try {
    const { basePort } = fixture;
    writeFileSync(
      fixture.envPath,
      "APP_ENV=dev\nAPP_BACKEND_PORT=" + basePort + "\nAPI_INSTANCE_COUNT=2\nWORKER_INSTANCE_COUNT=2\n",
    );
    foreground = spawn(
      process.execPath,
      [join(fixture.root, "scripts/dev/supervisor.mjs"), "dev", "--env-file=" + fixture.envPath],
      {
        cwd: fixture.root,
        env: baseEnv(fixture),
        stdio: ["ignore", "pipe", "pipe"],
        windowsHide: true,
      },
    );
    let stderr = "";
    foreground.stderr.setEncoding("utf8");
    foreground.stderr.on("data", (chunk) => (stderr += chunk));
    await waitForRecords(fixture.recordDir, 7);
    foreground.kill("SIGTERM");
    const result = await new Promise((resolve, reject) => {
      const timer = setTimeout(() => {
        foreground.kill("SIGKILL");
        reject(new Error("Timed out waiting for foreground supervisor to stop"));
      }, 10000);
      foreground.once("close", (code, signal) => {
        clearTimeout(timer);
        resolve({ code, signal });
      });
    });
    assert.equal(result.code, 0, stderr);
    assert.equal(existsSync(join(fixture.root, ".project2/control-token")), false);
    await assertReaped(fixture);
    for (let port = basePort; port <= basePort + 4; port += 1) {
      assert.equal(await portAvailable(port), true, "port " + port + " should be free");
    }
  } finally {
    if (foreground && foreground.exitCode === null && foreground.signalCode === null) {
      foreground.kill("SIGKILL");
    }
    await cleanupFixture(fixture);
  }
});
