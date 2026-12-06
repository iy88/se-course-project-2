import { resolve } from "node:path";
import { fileURLToPath } from "node:url";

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

export function readBackendPort() {
  const value = process.env.PROJECT2_BACKEND_PORT ?? "8080";
  const port = Number(value);
  if (!/^\d+$/.test(value) || !Number.isInteger(port) || port < 1 || port > 65535) {
    throw new Error("PROJECT2_BACKEND_PORT must be an integer from 1 to 65535");
  }
  return port;
}
