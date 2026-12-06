import { createRsbuild, loadConfig } from "@rsbuild/core";

async function createDevBuild() {
  return createRsbuild({
    loadEnv: true,
    config: async () => {
      const config = await loadConfig({ command: "dev", envMode: "development" });
      return { ...config, content: { ...config.content, mode: "development" } };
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
