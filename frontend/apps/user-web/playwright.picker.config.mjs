import { defineConfig } from "@playwright/test";
import { playwrightWorkers } from "../../e2e/support/config.mjs";

const port = 3102;
const baseURL = `http://127.0.0.1:${port}`;

export default defineConfig({
  testDir: "./e2e",
  testMatch: "**/material-picker*.spec.mjs",
  fullyParallel: true,
  workers: playwrightWorkers(),
  use: { baseURL, browserName: "chromium" },
  webServer: {
    command: "pnpm dev",
    url: baseURL,
    env: {
      PROJECT2_DEV_HOST: "127.0.0.1",
      PROJECT2_DEV_PORT: String(port),
      APP_BACKEND_PORT: process.env.PLAYWRIGHT_BACKEND_PORT ?? "18080",
      PICKER_HARNESS: "1",
    },
    reuseExistingServer: !process.env.CI,
  },
});
