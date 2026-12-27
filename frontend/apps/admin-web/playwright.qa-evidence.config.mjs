import { defineConfig } from "@playwright/test";
import { playwrightWorkers } from "../../e2e/support/config.mjs";

const port = Number(process.env.QA_EVIDENCE_PORT ?? 3418);
const baseURL = `http://127.0.0.1:${port}`;

export default defineConfig({
  testDir: "./e2e",
  outputDir: "test-results/qa-evidence",
  workers: playwrightWorkers(),
  projects: [
    {
      name: "regression",
      testMatch: ["**/qa-evidence.spec.mjs", "**/feedback.spec.mjs", "**/qa-labels.spec.mjs"],
    },
  ],
  use: { baseURL, browserName: "chromium" },
  webServer: {
    command: "node ../../dev.mjs",
    url: baseURL,
    env: {
      PROJECT2_DEV_HOST: "127.0.0.1",
      PROJECT2_DEV_PORT: String(port),
      APP_BACKEND_PORTS: process.env.PLAYWRIGHT_BACKEND_PORT ?? "18080",
    },
    reuseExistingServer: false,
  },
});
