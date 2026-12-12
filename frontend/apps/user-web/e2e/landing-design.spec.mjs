import { expect, test } from "@playwright/test";
import { createAccountDouble } from "./support/fake-account-api.mjs";
import { createDiscoveryDouble } from "./support/fake-discovery-api.mjs";

test("landing has a single branded home entry, honest discovery, and a shared footer", async ({
  page,
}) => {
  await createAccountDouble().attach(page);
  await createDiscoveryDouble({ empty: true }).attach(page);
  await page.goto("/");
  await expect(page.getByRole("heading", { name: "选一门课，开始学" })).toBeVisible();
  await expect(page.getByRole("link", { name: "课笺首页", exact: true })).toHaveCount(1);
  await expect(page.getByRole("link", { name: "首页", exact: true })).toHaveCount(0);
  const hero = page.locator(".landing-hero");
  await expect(hero.getByRole("link")).toHaveCount(1);
  const browseCourses = hero.getByRole("link", { name: "浏览课程", exact: true });
  await expect(browseCourses).toHaveCSS("background-color", "rgb(255, 255, 255)");
  await expect(page.getByText("暂无公开课程。")).toBeVisible();
  await page.getByText("不登录能看什么？").click();
  await expect(page.getByText("可以浏览公开首页。")).toBeVisible();
  await expect(page.getByRole("contentinfo")).toHaveText("© 课笺");

  await browseCourses.click();
  await expect(page).toHaveURL(/\/courses$/);
  await expect(page.getByRole("heading", { name: "课程目录" })).toBeVisible();
  await page.getByRole("banner").getByRole("link", { name: "登录", exact: true }).click();
  await expect(page).toHaveURL(/\/login$/);
  await expect(page.getByRole("heading", { name: "登录" })).toBeVisible();
  await page
    .getByRole("navigation", { name: "主导航" })
    .getByRole("link", { name: "问答" })
    .click();
  await expect(page).toHaveURL(/\/questions$/);
  await expect(page.getByRole("heading", { name: "看不懂的地方，直接问" })).toBeVisible();
  await expect(page.getByRole("link", { name: "课笺首页", exact: true })).toBeVisible();
});

test("mobile hamburger opens a full-screen drawer with the brand centered", async ({ page }) => {
  await page.setViewportSize({ width: 390, height: 844 });
  await createAccountDouble().attach(page);
  await createDiscoveryDouble().attach(page);
  await page.goto("/");
  const trigger = page.getByRole("button", { name: "打开导航" });
  const brand = page.getByRole("link", { name: "课笺首页" });
  const position = await brand.boundingBox();
  const left = await trigger.boundingBox();
  expect(Math.abs(position.x + position.width / 2 - 195)).toBeLessThan(2);
  expect(left.x + left.width).toBeLessThan(position.x);
  await expect(page.getByRole("navigation", { name: "主导航" })).toHaveCount(0);

  await trigger.click();
  const menu = page.getByRole("dialog", { name: "导航" });
  await expect(menu.getByRole("link", { name: "问答" })).toBeVisible();
  const close = menu.getByRole("button", { name: "关闭导航" });
  await expect(close).toBeFocused();
  await expect.poll(async () => (await menu.boundingBox())?.x).toBe(0);
  const bounds = await menu.boundingBox();
  expect(bounds.width).toBe(390);
  expect(bounds.height).toBe(844);

  await menu.getByText("探索课程").click();
  const category = menu.getByRole("link", { name: "计算机科学" });
  await expect(category).toBeVisible();
  await page.keyboard.press("Escape");
  await expect(menu).toBeHidden();
  await expect(trigger).toBeFocused();

  await trigger.click();
  if (!(await category.isVisible())) await menu.getByText("探索课程").click();
  await category.click();
  await expect(page).toHaveURL(/\/courses\?category=00000000-0000-4000-8000-000000001001$/);
  await expect(page.getByRole("heading", { name: "计算机科学", level: 1 })).toBeVisible();
  await expect(menu).toBeHidden();
});

test("questions opens the public preview without exposing unfinished course search", async ({
  page,
}) => {
  await createAccountDouble().attach(page);
  await page.goto("/");
  const header = page.getByRole("banner");
  await expect(header.getByRole("searchbox")).toHaveCount(0);
  await expect(header.getByRole("link", { name: "问答" })).toBeVisible();
  await expect(page.getByText("课程问答 · 功能预览")).toBeVisible();

  await page.setViewportSize({ width: 390, height: 844 });
  await expect(header.getByRole("button", { name: "打开课程搜索" })).toHaveCount(0);
  await header.getByRole("button", { name: "打开导航" }).click();
  const menu = page.getByRole("dialog", { name: "导航" });
  await menu.getByRole("link", { name: "问答" }).click();
  await expect(page).toHaveURL(/\/questions$/);
  await expect(menu).toBeHidden();

  await page.goto("/courses?q=数据结构");
  await expect(page.getByRole("heading", { name: "课程目录" })).toBeVisible();
  await expect(page.getByText("没有找到匹配的课程。")).toHaveCount(0);
});

test("the signed-in home goes to the personal dashboard without invented history", async ({
  page,
}) => {
  const account = createAccountDouble();
  account.signInAs("student@example.test");
  await account.attach(page);
  await page.goto("/");
  await expect(page).toHaveURL(/\/dashboard$/);
  const main = page.getByRole("main");
  await expect(main.getByRole("heading", { name: "学习空间", level: 1 })).toBeVisible();
  await expect(main.getByText("暂无学习记录。")).toBeVisible();
  await expect(main.getByText("暂无公开课程。")).toHaveCount(0);
  await expect(main.getByText("student@example.test")).toHaveCount(0);
  await expect(main.getByText("欢迎回来", { exact: false })).toHaveCount(0);
  await expect(page.getByRole("contentinfo")).toHaveText("© 课笺");
});
