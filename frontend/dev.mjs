import { basename } from "node:path";
import { parseArgs } from "node:util";
import { createRsbuild, loadConfig } from "@rsbuild/core";
import { host, requirePort, spaPorts } from "../scripts/dev/config.mjs";

const { values } = parseArgs({ options: { "backend-port": { type: "string" } } });
const backendPort = requirePort(values["backend-port"], "--backend-port");
const server = {
  host,
  port: spaPorts[basename(process.cwd())],
  strictPort: true,
  proxy: {
    "/api/v1": `http://${host}:${backendPort}`,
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

const rsbuild = await createDevBuild();
await rsbuild.startDevServer();
