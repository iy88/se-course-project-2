import { defineConfig } from "@playwright/test";

export default defineConfig({
  testDir: "./pwa",
  outputDir: "test-results/pwa",
  use: { browserName: "chromium" },
});
