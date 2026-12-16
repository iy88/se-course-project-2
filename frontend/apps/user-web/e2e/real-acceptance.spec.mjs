import { mkdirSync, readFileSync } from "node:fs";
import { resolve } from "node:path";
import { expect, test } from "@playwright/test";

// Opt-in only. This spec never installs a route double: it talks to the real acceptance backend
// through the real same-origin development proxy.
test.skip(
  process.env.I0203_REAL_UI !== "1",
  "Set I0203_REAL_UI=1 to run the real-API browser check",
);
test.use({ baseURL: "http://localhost:3100" });

const output = "/Users/iy88/Work/SE/issue-81-search-acceptance/results/ui";
const credentials =
  process.env.I0203_CREDENTIALS ?? "/private/tmp/issue81-acceptance-private/student.credentials";

function loginCredentials() {
  const lines = readFileSync(credentials, "utf8").split(/\r?\n/u);
  const email = lines.find((line) => line.startsWith("email="))?.slice("email=".length);
  const password = lines.find((line) => line.startsWith("password="))?.slice("password=".length);
  if (!email || !password) throw new Error("Acceptance credentials are incomplete");
  return { email, password };
}

async function search(page, keyword) {
  await page.locator("#course-search-input").fill(keyword);
  await page.locator(".course-search-form").getByRole("button", { name: "搜索" }).click();
}

test("real API public and signed-in discovery/search", async ({ page }) => {
  mkdirSync(output, { recursive: true });
  await page.setViewportSize({ width: 1280, height: 900 });

  await page.goto("/");
  await expect(page.getByRole("heading", { name: "发现课程" })).toBeVisible();
  await expect(page.getByRole("heading", { name: "工业工程", exact: true })).toBeVisible();
  await expect(page.locator(".course-card")).toHaveCount(4);
  await page.screenshot({ path: resolve(output, "01-public-home-real.png"), fullPage: true });

  await page.goto("/courses");
  await expect(page.getByRole("heading", { name: "课程目录", level: 1 })).toBeVisible();
  await search(page, "工业传感器");
  await expect(page.locator(".course-card")).not.toHaveCount(0);
  await expect(
    page.locator(".course-card-title").filter({ hasText: "工业传感器漂移与补偿" }),
  ).toBeVisible();
  await page.screenshot({ path: resolve(output, "02-public-search-real.png"), fullPage: true });
  await search(page, "静置回弹偏置");
  await expect(page.getByText("没有找到符合条件的课程。")).toBeVisible();
  await page.screenshot({
    path: resolve(output, "03-public-private-term-empty-real.png"),
    fullPage: true,
  });

  const { email, password } = loginCredentials();
  await page.goto("/login");
  await page.getByLabel("邮箱").fill(email);
  await page.getByLabel("密码").fill(password);
  await page.getByRole("button", { name: "登录", exact: true }).click();
  await expect(page).toHaveURL(/\/dashboard$/);
  await expect(page.getByRole("heading", { name: "学习空间", level: 1 })).toBeVisible();
  await expect(page.getByRole("heading", { name: "发现课程" })).toBeVisible();
  await page.screenshot({
    path: resolve(output, "04-dashboard-discovery-real.png"),
    fullPage: true,
  });

  await page.goto("/courses");
  await search(page, "静置回弹偏置");
  await expect(page.locator(".course-card")).toHaveCount(1);
  await expect(
    page.locator(".course-card-title").filter({ hasText: "工业传感器漂移与补偿" }),
  ).toBeVisible();
  await page.screenshot({ path: resolve(output, "05-login-section-hit-real.png"), fullPage: true });

  await search(page, "层流风幕旁路");
  await expect(page.locator(".course-card")).toHaveCount(2);
  await expect(
    page.locator(".course-card-match").filter({ hasText: "共享讲义" }).first(),
  ).toBeVisible();
  await page.screenshot({
    path: resolve(output, "06-login-material-two-courses-real.png"),
    fullPage: true,
  });

  await search(page, "终末校准尾词");
  await expect(
    page.locator(".course-card-title").filter({ hasText: "工业传感器漂移与补偿" }),
  ).toBeVisible();
  await page.screenshot({ path: resolve(output, "07-login-long-tail-real.png"), fullPage: true });

  await page.setViewportSize({ width: 390, height: 844 });
  await page.goto("/");
  await expect(page.getByRole("heading", { name: "发现课程" })).toBeVisible();
  await page.screenshot({
    path: resolve(output, "08-public-home-real-narrow.png"),
    fullPage: true,
  });
});
