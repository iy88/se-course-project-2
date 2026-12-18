import { expect, test } from "@playwright/test";
import { createAccountDouble } from "./support/fake-account-api.mjs";
import { createDiscoveryDouble } from "./support/fake-discovery-api.mjs";

test("home discovery loads three cards, an authoritative zero and category entries", async ({
  page,
}) => {
  const account = createAccountDouble();
  const discovery = createDiscoveryDouble();
  await account.attach(page);
  await discovery.attach(page);

  await page.goto("/");
  await expect(page.getByRole("heading", { name: "发现课程" })).toBeVisible();
  await expect(page.getByRole("heading", { name: "计算机科学", exact: true })).toBeVisible();
  const group = page.locator(".discovery-group").filter({ hasText: "计算机科学" });
  await expect(group.locator(".course-card")).toHaveCount(3);
  await expect(group.getByText("0 人访问")).toBeVisible();
  await expect(group.getByText("人访问")).toHaveCount(2);
  await expect(group.getByRole("link", { name: "查看全部" })).toHaveAttribute(
    "href",
    "/courses?category=00000000-0000-4000-8000-000000001001",
  );
});

test("explore searches, shows empty and retry states, and keeps the URL filter", async ({
  page,
}) => {
  const account = createAccountDouble();
  const discovery = createDiscoveryDouble();
  await account.attach(page);
  await discovery.attach(page);

  await page.goto("/courses");
  await expect(page.getByRole("heading", { name: "课程目录", level: 1 })).toBeVisible();
  await page.locator("#course-search-input").fill("图");
  await page.locator(".course-search-form").getByRole("button", { name: "搜索" }).click();
  await expect(page).toHaveURL(/keyword=%E5%9B%BE/);
  await expect(page.locator(".course-card")).toHaveCount(1);
  await expect(page.getByText("“图”的搜索结果")).toBeVisible();

  await page.locator("#course-search-input").fill("无结果");
  await page.locator(".course-search-form").getByRole("button", { name: "搜索" }).click();
  await expect(page.getByText("没有找到符合条件的课程。")).toBeVisible();

  discovery.failSearch();
  await page.locator("#course-search-input").fill("网络");
  await page.locator(".course-search-form").getByRole("button", { name: "搜索" }).click();
  await expect(page.getByRole("alert")).toContainText("暂时无法加载课程");
  discovery.clearFailures();
  await page.getByRole("button", { name: "重试" }).click();
  await expect(page.locator(".course-card")).not.toHaveCount(0);
});

test("tag and category filters are applied together and remain removable", async ({ page }) => {
  const account = createAccountDouble();
  const discovery = createDiscoveryDouble();
  await account.attach(page);
  await discovery.attach(page);

  await page.goto("/courses?category=00000000-0000-4000-8000-000000001001");
  await expect(page.getByRole("heading", { name: "计算机科学", level: 1 })).toBeVisible();
  await expect(page.getByText("标签 3001")).toHaveCount(0);
  await page.getByRole("button", { name: "数据结构与算法" }).click();
  await expect(page).toHaveURL(/tagIds=/);
  await expect(page.getByRole("button", { name: "数据结构与算法" })).toHaveClass(
    /filter-chip-selected/,
  );
  await expect(page.locator(".course-card")).toHaveCount(2);
  await expect(page.locator(".search-summary")).toHaveText("本页 2 门课程（公开结果）");

  await page.getByRole("button", { name: "数学", exact: true }).click();
  await expect(page.getByRole("heading", { name: "数学", level: 1 })).toBeVisible();
  await expect(page.getByRole("button", { name: "数据结构与算法" })).toHaveClass(
    /filter-chip-selected/,
  );
  await page.getByRole("button", { name: "数据结构与算法" }).click();
  await expect(page).not.toHaveURL(/tagIds=/);
});

test("a signed-in search can show an authorized material match", async ({ page }) => {
  const account = createAccountDouble();
  const discovery = createDiscoveryDouble();
  await account.attach(page);
  await discovery.attach(page);
  account.signInAs("student@example.test");

  await page.goto("/dashboard");
  await expect(page.getByRole("heading", { name: "学习空间", level: 1 })).toBeVisible();
  await page.goto("/courses");
  await page.locator("#course-search-input").fill("资料");
  await page.locator(".course-search-form").getByRole("button", { name: "搜索" }).click();
  await expect(page.getByText("讲义中的关键段落").first()).toBeVisible();
  await expect(page.locator(".course-card")).toHaveCount(5);
});
