import { expect, test } from "@playwright/test";
import { createAccountDouble } from "./support/fake-account-api.mjs";

test("landing has a single branded home entry, honest discovery, and a shared footer", async ({
  page,
}) => {
  await createAccountDouble().attach(page);
  await page.goto("/");
  await expect(page.getByRole("heading", { name: "选一门课，开始学" })).toBeVisible();
  await expect(page.getByRole("link", { name: "课笺首页", exact: true })).toHaveCount(1);
  await expect(page.getByRole("link", { name: "首页", exact: true })).toHaveCount(0);
  const hero = page.locator(".landing-hero");
  await expect(hero.getByRole("link")).toHaveCount(1);
  const signIn = hero.getByRole("link", { name: "登录", exact: true });
  await expect(signIn).toHaveCSS("background-color", "rgb(255, 255, 255)");
  await expect(page.getByText("暂无公开课程。")).toBeVisible();
  await page.getByText("不登录能看什么？").click();
  await expect(page.getByText("可以浏览公开首页。")).toBeVisible();
  await expect(page.getByRole("contentinfo")).toHaveText("© 课笺");

  await signIn.click();
  await expect(page).toHaveURL(/\/login$/);
  await expect(page.getByRole("heading", { name: "登录" })).toBeVisible();
  await expect(page.getByRole("navigation", { name: "主导航" })).toBeVisible();
  await expect(page.getByRole("link", { name: "课笺首页", exact: true })).toBeVisible();
});

test("mobile hamburger opens a full-screen drawer with the brand centered", async ({ page }) => {
  await page.setViewportSize({ width: 390, height: 844 });
  await createAccountDouble().attach(page);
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
  await expect(page).toHaveURL(/\/courses\?category=computing$/);
  await expect(page.getByRole("heading", { name: "计算机科学", level: 1 })).toBeVisible();
  await expect(menu).toBeHidden();
});

test("mobile search can be dismissed after typing without leaving the page", async ({ page }) => {
  await page.setViewportSize({ width: 390, height: 844 });
  await createAccountDouble().attach(page);
  await page.goto("/");
  const search = page.getByRole("button", { name: "打开课程搜索" });
  const dialog = page.getByRole("dialog", { name: "搜索课程" });
  const input = dialog.getByRole("searchbox");
  await search.click();
  await expect(input).toBeFocused();
  await input.fill("数据结构");
  await dialog.getByRole("button", { name: "取消" }).click();
  await expect(dialog).toBeHidden();
  await expect(search).toBeFocused();
  await expect(page).toHaveURL(/\/$/);
  await search.click();
  await expect(input).toHaveValue("");
  await input.fill("数据结构");
  await page.keyboard.press("Escape");
  await expect(dialog).toBeHidden();
  await expect(search).toBeFocused();
  await expect(page.getByRole("dialog", { name: "导航" })).toHaveCount(0);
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
