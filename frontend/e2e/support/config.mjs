import { defineConfig } from "@playwright/test";

export function appTestConfig(port) {
  const baseURL = `http://127.0.0.1:${port}`;
  return defineConfig({
    testDir: "./e2e",
    use: { baseURL, browserName: "chromium" },
    webServer: { command: "pnpm dev", url: baseURL, reuseExistingServer: false },
  });
}
