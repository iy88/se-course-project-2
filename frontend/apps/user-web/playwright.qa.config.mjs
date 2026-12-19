import { defineConfig } from "@playwright/test";
import { playwrightWorkers } from "../../e2e/support/config.mjs";

const port = 3103;
const baseURL = `http://127.0.0.1:${port}`;

export default defineConfig({
  testDir: "./e2e",
  outputDir: "test-results-qa",
  workers: playwrightWorkers(),
  projects: [
    { name: "regression", testMatch: "**/qa.spec.mjs" },
    { name: "screenshots", testMatch: "**/qa-screenshots.spec.mjs" },
  ],
  use: { baseURL, browserName: "chromium" },
  webServer: {
    command: "pnpm exec rsbuild dev -c e2e/qa-harness/rsbuild.config.mjs",
    url: baseURL,
    env: {
      PROJECT2_DEV_HOST: "127.0.0.1",
      PROJECT2_DEV_PORT: String(port),
      APP_BACKEND_PORT: process.env.PLAYWRIGHT_BACKEND_PORT ?? "18080",
    },
    reuseExistingServer: !process.env.CI,
  },
});
