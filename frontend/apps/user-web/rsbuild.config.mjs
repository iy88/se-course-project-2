import { defineConfig } from "@rsbuild/core";
import { pluginReact } from "@rsbuild/plugin-react";
import { createAppConfig, materialDefines } from "../../rsbuild.shared.mjs";

const qaHarness = process.env.QA_HARNESS === "1";

export default qaHarness
  ? defineConfig({
      plugins: [pluginReact()],
      html: { title: "问答工作区验收", template: "./e2e/qa-harness/index.html" },
      source: { define: materialDefines(), entry: { index: "./e2e/qa-harness/index.tsx" } },
    })
  : createAppConfig({ title: "课笺" });
