import { defineConfig } from "@rsbuild/core";
import { pluginReact } from "@rsbuild/plugin-react";

const host = process.env.PROJECT2_DEV_HOST ?? "127.0.0.1";
const port = Number(process.env.PROJECT2_DEV_PORT ?? "3104");

export default defineConfig({
  plugins: [pluginReact()],
  html: { title: "问答", template: "./e2e/qa-components/index.html" },
  source: { entry: { index: "./e2e/qa-components/index.tsx" } },
  server: { host, port, strictPort: true },
});
