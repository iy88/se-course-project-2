import { existsSync, readFileSync } from "node:fs";
import { resolve } from "node:path";
import { fileURLToPath } from "node:url";
import { parseEnv } from "node:util";

export const root = fileURLToPath(new URL("../../", import.meta.url));
export const stateDirectory = resolve(root, ".project2");
export const tokenFile = resolve(stateDirectory, "control-token");
export const logFile = resolve(stateDirectory, "dev.log");
export const host = "127.0.0.1";

const defaults = {
  backend: ["PROJECT2_BACKEND_PORT", 8080],
  user: ["PROJECT2_USER_WEB_PORT", 3000],
  admin: ["PROJECT2_ADMIN_WEB_PORT", 3001],
  control: ["PROJECT2_CONTROL_PORT", 3002],
};

export function loadConfig() {
  const envPath = resolve(root, "backend", ".env");
  const fileEnvironment = existsSync(envPath) ? parseEnv(readFileSync(envPath, "utf8")) : {};
  const backendEnvironment = { ...fileEnvironment, ...process.env };

  const ports = {};
  const owners = new Map();
  for (const [service, [key, defaultPort]] of Object.entries(defaults)) {
    const environment = service === "backend" ? backendEnvironment : process.env;
    const value = environment[key] ?? String(defaultPort);
    const port = Number(value);
    if (!/^\d+$/.test(value) || !Number.isInteger(port) || port < 1 || port > 65535) {
      throw new Error(`${key} must be an integer from 1 to 65535`);
    }
    if (owners.has(port)) throw new Error(`${key} and ${owners.get(port)} both use port ${port}`);
    owners.set(port, key);
    ports[service] = port;
  }
  return { ...ports, backendEnvironment };
}
