import { defineConfig } from "@rsbuild/core";
import { pluginReact } from "@rsbuild/plugin-react";

export function createAppConfig({ title, portVariable, defaultPort }) {
  return defineConfig({
    plugins: [pluginReact()],
    html: { title, template: "./index.html" },
    server: {
      host: "127.0.0.1",
      port: Number(process.env[portVariable] ?? defaultPort),
      strictPort: true,
      proxy: {
        "/api/v1": `http://127.0.0.1:${process.env.PROJECT2_BACKEND_PORT ?? 8080}`,
      },
    },
  });
}
