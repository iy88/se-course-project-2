import { basename } from "node:path";
import { createRsbuild, loadConfig } from "@rsbuild/core";
import { host, readBackendPort, spaPorts } from "../scripts/dev/config.mjs";

const server = {
  host,
  port: spaPorts[basename(process.cwd())],
  strictPort: true,
  proxy: {
    "/api/v1": `http://${host}:${readBackendPort()}`,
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
