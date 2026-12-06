import { existsSync, readFileSync } from "node:fs";
import { resolve } from "node:path";
import { fileURLToPath } from "node:url";
import { parseEnv } from "node:util";

export const root = fileURLToPath(new URL("../../", import.meta.url));
export const stateDirectory = resolve(root, ".project2");
export const tokenFile = resolve(stateDirectory, "control-token");
export const logFile = resolve(stateDirectory, "dev.log");
export const host = "127.0.0.1";

export const spaPorts = {
  "user-web": 3000,
  "admin-web": 3001,
};
const controlPort = 3002;

function loadBackendEnvironment() {
  const envPath = resolve(root, "backend", ".env");
  const fileEnvironment = existsSync(envPath) ? parseEnv(readFileSync(envPath, "utf8")) : {};
  return { ...fileEnvironment, ...process.env };
}

export function requirePort(value, name) {
  const port = Number(value);
  if (!/^\d+$/.test(value) || !Number.isInteger(port) || port < 1 || port > 65535) {
    throw new Error(`${name} must be an integer from 1 to 65535`);
  }
  return port;
}

export function loadConfig() {
  const backendEnvironment = loadBackendEnvironment();
  const backend = requirePort(backendEnvironment.PROJECT2_BACKEND_PORT, "PROJECT2_BACKEND_PORT");
  if ([...Object.values(spaPorts), controlPort].includes(backend)) {
    throw new Error("PROJECT2_BACKEND_PORT conflicts with a local development port (3000–3002)");
  }
  return { backend, control: controlPort, backendEnvironment };
}
