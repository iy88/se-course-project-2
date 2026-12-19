import { expect, test } from "@playwright/test";
import { createAccountDouble } from "./support/fake-account-api.mjs";
import { createDiscoveryDouble } from "./support/fake-discovery-api.mjs";
import { READING_IDS, createReadingDouble } from "./support/fake-reading-api.mjs";

const courseId = "00000000-0000-4000-8000-000000002001";
const detailRequest = /^\/api\/v1\/courses\/[0-9a-f-]{36}(?:\/|$)/iu;

function collectDetailRequests(page) {
  const requests = [];
  page.on("request", (request) => {
    const pathname = new URL(request.url()).pathname;
    if (detailRequest.test(pathname)) requests.push(pathname);
  });
  return requests;
}

async function attachDoubles(page) {
  const account = createAccountDouble();
  const discovery = createDiscoveryDouble();
  await account.attach(page);
  await discovery.attach(page);
  return { account, discovery };
}

test("anonymous discovery card opens the course detail guard as 403", async ({ page }) => {
  await attachDoubles(page);
  const details = collectDetailRequests(page);

  await page.goto("/");
  const group = page.locator(".discovery-group").filter({ hasText: "计算机科学" });
  await group.locator(".course-card-link").first().click();

  await expect(page).toHaveURL(new RegExp(`/courses/${courseId}$`));
  await expect(page.getByText("403", { exact: true })).toBeVisible();
  await expect(page.getByRole("heading", { name: "登录后可查看课程详情" })).toBeVisible();
  await expect(
    page.locator(".forbidden-card").getByRole("link", { name: "登录", exact: true }),
  ).toHaveAttribute("href", `/login?redirect=${encodeURIComponent(`/courses/${courseId}`)}`);
  await expect(
    page.locator(".forbidden-card").getByRole("link", { name: "返回课程列表" }),
  ).toHaveAttribute("href", "/courses");
  expect(details).toHaveLength(0);
});

test("anonymous course login preserves the requested course and returns to it after sign-in", async ({
  page,
}) => {
  await attachDoubles(page);
  const reading = createReadingDouble();
  await reading.attach(page);
  const details = collectDetailRequests(page);
  const coursePath = `/courses/${READING_IDS.courseId}`;

  await page.goto(coursePath);
  const loginLink = page
    .locator(".forbidden-card")
    .getByRole("link", { name: "登录", exact: true });
  await expect(loginLink).toHaveAttribute(
    "href",
    `/login?redirect=${encodeURIComponent(coursePath)}`,
  );
  expect(details).toHaveLength(0);

  await loginLink.click();
  await expect(page).toHaveURL(/\/login\?redirect=/u);
  await page.getByLabel("邮箱").fill("student@example.test");
  await page.getByLabel("密码").fill("mock-pass-1234");
  await page.getByRole("button", { name: "登录", exact: true }).click();

  await expect(page).toHaveURL(new RegExp(`${coursePath}$`, "u"));
  await expect(page.getByRole("heading", { name: "数据结构示例课", level: 1 })).toBeVisible();
  await expect(page.getByRole("navigation", { name: "课程目录" })).toBeVisible();
  await expect(page.getByRole("link", { name: "开始学习" })).toBeVisible();
  await expect.poll(() => details.length).toBeGreaterThan(0);
  await expect.poll(() => reading.visitCalls.length).toBe(1);
});
