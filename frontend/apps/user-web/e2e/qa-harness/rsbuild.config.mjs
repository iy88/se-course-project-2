import { defineConfig } from "@rsbuild/core";
import { pluginReact } from "@rsbuild/plugin-react";
import { materialDefines } from "../../../../rsbuild.shared.mjs";

const host = process.env.PROJECT2_DEV_HOST ?? "127.0.0.1";
const port = Number(process.env.PROJECT2_DEV_PORT ?? "3103");
const backendPort = process.env.APP_BACKEND_PORT ?? "18080";

export default defineConfig({
  plugins: [pluginReact()],
  html: { title: "问答工作区验收", template: "./e2e/qa-harness/index.html" },
  source: { define: materialDefines(), entry: { index: "./e2e/qa-harness/index.tsx" } },
  server: {
    host,
    port,
    strictPort: true,
    proxy: {
      "/api/v1": {
        target: `http://${host}:${backendPort}`,
        changeOrigin: false,
      },
    },
  },
});
