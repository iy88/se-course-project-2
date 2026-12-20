import { basename } from "node:path";
import { createRsbuild, loadConfig } from "@rsbuild/core";
import { createDevApiProxy, parseBackendPorts } from "./dev-proxy.mjs";

const app = basename(process.cwd());
const defaultPorts = {
  "user-web": 3000,
  "admin-web": 3001,
};

function integerPort(name, value) {
  const port = Number(value);
  if (!/^\d+$/.test(value) || !Number.isInteger(port) || port < 1 || port > 65535) {
    throw new Error(`${name} must be an integer from 1 to 65535`);
  }
  return port;
}

const host = process.env.PROJECT2_DEV_HOST ?? "127.0.0.1";
const port = process.env.PROJECT2_DEV_PORT
  ? integerPort("PROJECT2_DEV_PORT", process.env.PROJECT2_DEV_PORT)
  : defaultPorts[app];
const backendPorts = parseBackendPorts(process.env);

if (!port) {
  throw new Error(`No default development port is configured for ${app}`);
}

let apiProxy;
let backendTarget = `http://${host}:${backendPorts[0]}`;
if (backendPorts.length > 1) {
  apiProxy = createDevApiProxy({ host, ports: backendPorts });
  const proxyPort = await apiProxy.start();
  backendTarget = `http://${host}:${proxyPort}`;
  process.once("exit", () => {
    void apiProxy.close();
  });
}

const server = {
  host,
  port,
  strictPort: true,
  proxy: {
    "/api/v1": {
      target: backendTarget,
      // Preserve the browser-facing host and port for the API origin check.
      changeOrigin: false,
    },
  },
};

async function createDevBuild() {
  return createRsbuild({
    loadEnv: false,
    config: async () => {
      const config = await loadConfig({ command: "dev", envMode: "development" });
      return { ...config, content: { ...config.content, mode: "development", server } };
    },
    restart: async ({ options }) => {
      const rsbuild = await createDevBuild();
      await rsbuild.startDevServer(options);
      return true;
    },
  });
}

try {
  const rsbuild = await createDevBuild();
  await rsbuild.startDevServer();
} catch (error) {
  await apiProxy?.close();
  throw error;
}
