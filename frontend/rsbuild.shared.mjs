import { defineConfig } from "@rsbuild/core";
import { fileURLToPath } from "node:url";
import { pluginReact } from "@rsbuild/plugin-react";

function positiveInteger(name, value) {
  const number = Number(value);
  if (!Number.isSafeInteger(number) || number < 1) {
    throw new Error(`${name} must contain positive integers`);
  }
  return number;
}

export function materialDefines() {
  const pageSizes = (process.env.PUBLIC_MATERIAL_PAGE_SIZES ?? "10,20,50")
    .split(",")
    .map((value) => positiveInteger("PUBLIC_MATERIAL_PAGE_SIZES", value));
  const pageSize = positiveInteger(
    "PUBLIC_MATERIAL_PAGE_SIZE",
    process.env.PUBLIC_MATERIAL_PAGE_SIZE ?? "20",
  );
  if (!pageSizes.includes(pageSize)) {
    throw new Error("PUBLIC_MATERIAL_PAGE_SIZES must include PUBLIC_MATERIAL_PAGE_SIZE");
  }
  const uploadTimeoutMs = positiveInteger(
    "PUBLIC_MATERIAL_UPLOAD_TIMEOUT_MS",
    process.env.PUBLIC_MATERIAL_UPLOAD_TIMEOUT_MS ?? "45000",
  );
  return {
    __MATERIAL_SETTINGS__: JSON.stringify({ pageSizes, pageSize }),
    __OBJECT_UPLOAD_IDLE_TIMEOUT_MS__: JSON.stringify(uploadTimeoutMs),
  };
}

export function createAppConfig({ title }) {
  return defineConfig({
    plugins: [pluginReact()],
    source: { define: materialDefines() },
    html: {
      title,
      template: "./index.html",
      favicon: fileURLToPath(new URL("./assets/favicon.ico", import.meta.url)),
    },
  });
}
