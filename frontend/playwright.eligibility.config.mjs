import { resolve } from "node:path";
import { defineConfig } from "@playwright/test";

const acceptanceDir = process.env.I0205_ACCEPTANCE_DIR;
if (!acceptanceDir) {
  throw new Error("Run via scripts/test-i0205-eligibility-browser.sh or set I0205_ACCEPTANCE_DIR");
}

export default defineConfig({
  testDir: "./e2e/eligibility",
  testMatch: "**/eligibility-real-acceptance.spec.mjs",
  fullyParallel: false,
  workers: 1,
  retries: 0,
  timeout: 120_000,
  expect: { timeout: 15_000 },
  reporter: [["list"]],
  outputDir: resolve(acceptanceDir, "playwright-results"),
  use: {
    browserName: "chromium",
    headless: true,
    actionTimeout: 15_000,
    navigationTimeout: 30_000,
    screenshot: "off",
    trace: "off",
    video: "off",
  },
});
