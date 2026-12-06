import { defineConfig } from "@rsbuild/core";
import { pluginReact } from "@rsbuild/plugin-react";

export function createAppConfig({ title }) {
  return defineConfig({
    plugins: [pluginReact()],
    html: { title, template: "./index.html" },
  });
}
