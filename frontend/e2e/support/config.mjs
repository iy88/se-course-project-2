import { defineConfig } from "@playwright/test";

export function playwrightWorkers() {
  const raw = process.env.PLAYWRIGHT_WORKERS;
  if (raw === undefined) return process.env.CI ? 2 : undefined;
  const value = Number(raw);
  if (!Number.isInteger(value) || value < 1) {
    throw new Error("PLAYWRIGHT_WORKERS must be a positive integer");
  }
  return value;
}

export function appTestConfig(port) {
  const testPort = port + 100;
  const baseURL = `http://127.0.0.1:${testPort}`;
  return defineConfig({
    testDir: "./e2e",
    workers: playwrightWorkers(),
    projects: [
      { name: "regression", testIgnore: "**/screenshots.spec.mjs", fullyParallel: true },
      { name: "screenshots", testMatch: "**/screenshots.spec.mjs" },
    ],
    use: { baseURL, browserName: "chromium" },
    webServer: {
      command: "pnpm dev",
      url: baseURL,
      env: {
        PROJECT2_DEV_HOST: "127.0.0.1",
        PROJECT2_DEV_PORT: String(testPort),
        APP_BACKEND_PORTS: process.env.PLAYWRIGHT_BACKEND_PORT ?? "18080",
      },
      reuseExistingServer: !process.env.CI,
    },
  });
}
