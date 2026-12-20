import { readFileSync } from "node:fs";
import { resolve } from "node:path";
import { fileURLToPath } from "node:url";
import { parseEnv } from "node:util";

export const root = fileURLToPath(new URL("../../", import.meta.url));
export const stateDirectory = resolve(root, ".project2");
export const tokenFile = resolve(stateDirectory, "control-token");
export const logFile = resolve(stateDirectory, "dev.log");
export const host = "127.0.0.1";
export const controlPort = 3002;

export const spaPorts = {
  "user-web": 3000,
  "admin-web": 3001,
};

const reservedPorts = new Set([...Object.values(spaPorts), controlPort]);
const instanceCountDefaults = {
  API_INSTANCE_COUNT: 2,
  WORKER_INSTANCE_COUNT: 2,
};

function portValue(name, value) {
  if (typeof value !== "string" || !/^\d+$/.test(value)) {
    throw new Error(`${name} must be an integer from 1 to 65535`);
  }
  const port = Number(value);
  if (!Number.isInteger(port) || port < 1 || port > 65535) {
    throw new Error(`${name} must be an integer from 1 to 65535`);
  }
  return port;
}

function readEnvSettings(envPath) {
  try {
    return parseEnv(readFileSync(envPath, "utf8"));
  } catch {
    throw new Error(`Could not read settings from ${envPath}`);
  }
}

function instanceCount(name, fileSettings, env) {
  const value = env[name] !== undefined ? env[name] : fileSettings[name];
  if (value === undefined) return instanceCountDefaults[name];
  if (typeof value !== "string" || !/^\d+$/.test(value)) {
    throw new Error(`${name} must be a positive integer`);
  }
  const count = Number(value);
  if (!Number.isSafeInteger(count) || count < 1) {
    throw new Error(`${name} must be a positive integer`);
  }
  return count;
}

export function planBackendInstances(backendPort, apiInstanceCount, workerInstanceCount) {
  if (!Number.isInteger(backendPort) || backendPort < 1 || backendPort > 65535) {
    throw new Error("APP_BACKEND_PORT must be an integer from 1 to 65535");
  }
  const counts = [apiInstanceCount, workerInstanceCount];
  for (const count of counts) {
    if (!Number.isInteger(count) || count < 1) {
      throw new Error("Instance counts must be positive integers");
    }
  }

  const instances = [];
  let port = backendPort;
  function addInstances(role, count) {
    for (let instance = 1; instance <= count; instance += 1) {
      const name = `${role}-${instance}`;
      if (port > 65535) {
        throw new Error(`Instance ports starting at APP_BACKEND_PORT ${backendPort} exceed 65535`);
      }
      if (reservedPorts.has(port)) {
        const subject = role === "api" && instance === 1 ? "APP_BACKEND_PORT" : `${name} port`;
        throw new Error(`${subject} conflicts with a local development port (3000–3002)`);
      }
      instances.push({ name, role, instance, port });
      port += 1;
    }
  }
  addInstances("api", apiInstanceCount);
  addInstances("worker", workerInstanceCount);
  addInstances("scheduler", 1);
  return instances;
}

export function readSupervisorSettings(envPath, env = process.env) {
  const fileSettings = readEnvSettings(envPath);
  const backendPort = portValue(
    `APP_BACKEND_PORT in ${envPath}`,
    fileSettings.APP_BACKEND_PORT,
  );
  const apiInstanceCount = instanceCount("API_INSTANCE_COUNT", fileSettings, env);
  const workerInstanceCount = instanceCount("WORKER_INSTANCE_COUNT", fileSettings, env);
  return {
    backendPort,
    apiInstanceCount,
    workerInstanceCount,
    instances: planBackendInstances(backendPort, apiInstanceCount, workerInstanceCount),
  };
}

export function readBackendPort(envPath) {
  return portValue(
    `APP_BACKEND_PORT in ${envPath}`,
    readEnvSettings(envPath).APP_BACKEND_PORT,
  );
}
