import { defineConfig } from "@playwright/test";

export function appTestConfig(port) {
  const testPort = port + 100;
  const baseURL = `http://127.0.0.1:${testPort}`;
  return defineConfig({
    testDir: "./e2e",
    projects: [
      { name: "regression", testIgnore: "**/screenshots.spec.mjs" },
      { name: "screenshots", testMatch: "**/screenshots.spec.mjs" },
    ],
    use: { baseURL, browserName: "chromium" },
    webServer: {
      command: "pnpm dev",
      url: baseURL,
      env: {
        PROJECT2_DEV_HOST: "127.0.0.1",
        PROJECT2_DEV_PORT: String(testPort),
        APP_BACKEND_PORT: process.env.PLAYWRIGHT_BACKEND_PORT ?? "18080",
      },
      reuseExistingServer: !process.env.CI,
    },
  });
}
