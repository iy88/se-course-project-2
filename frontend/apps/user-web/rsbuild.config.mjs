import { defineConfig } from "@rsbuild/core";
import { pluginReact } from "@rsbuild/plugin-react";
import { createAppConfig, materialDefines } from "../../rsbuild.shared.mjs";

const pickerHarness = process.env.PICKER_HARNESS === "1";

export default pickerHarness
  ? defineConfig({
      plugins: [pluginReact()],
      html: { title: "资料选择组件验收", template: "./e2e/harness/index.html" },
      source: { define: materialDefines(), entry: { index: "./e2e/harness/index.tsx" } },
    })
  : createAppConfig({ title: "课笺" });
