import { defineConfig } from "@rsbuild/core";
import { fileURLToPath } from "node:url";
import { pluginReact } from "@rsbuild/plugin-react";

export function createAppConfig({ title }) {
  return defineConfig({
    plugins: [pluginReact()],
    html: {
      title,
      template: "./index.html",
      favicon: fileURLToPath(new URL("./assets/favicon.ico", import.meta.url)),
    },
  });
}
