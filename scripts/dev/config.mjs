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

function portValue(name, value) {
  const port = Number(value);
  if (!/^\d+$/.test(value) || !Number.isInteger(port) || port < 1 || port > 65535) {
    throw new Error(`${name} must be an integer from 1 to 65535`);
  }
  return port;
}

export function readBackendPort(envPath) {
  let value;
  try {
    value = parseEnv(readFileSync(envPath, "utf8")).APP_BACKEND_PORT;
  } catch {
    throw new Error(`Could not read settings from ${envPath}`);
  }
  return portValue(`APP_BACKEND_PORT in ${envPath}`, value);
}
