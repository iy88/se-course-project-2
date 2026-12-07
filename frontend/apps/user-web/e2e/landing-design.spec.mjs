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
  await page.getByRole("link", { name: "浏览课程" }).click();
  await expect(page).toHaveURL(/#discover$/);
  await expect(page.getByText("暂无公开课程。")).toBeVisible();
  await page.getByText("不登录能看什么？").click();
  await expect(page.getByText("可以浏览公开首页。")).toBeVisible();
  await expect(page.getByRole("contentinfo")).toHaveText("© 课笺");

  await page.goto("/login");
  await expect(page.getByRole("heading", { name: "登录" })).toBeVisible();
  await expect(page.getByRole("navigation", { name: "主导航" })).toHaveCount(0);
  await expect(page.getByRole("link", { name: "课笺首页", exact: true })).toBeVisible();
});

test("mobile exploration occupies the viewport, closes with Escape and returns focus", async ({
  page,
}) => {
  await page.setViewportSize({ width: 390, height: 844 });
  await createAccountDouble().attach(page);
  await page.goto("/");
  const trigger = page.getByRole("button", { name: "打开导航" });
  await trigger.click();
  const menu = page.getByRole("dialog", { name: "探索" });
  await expect(menu).toBeVisible();
  await expect(menu.getByRole("link", { name: "发现课程" })).toBeVisible();
  const box = await menu.boundingBox();
  expect(Math.round(box?.width ?? 0)).toBe(390);
  expect(Math.round(box?.height ?? 0)).toBe(844);
  await page.keyboard.press("Escape");
  await expect(menu).toBeHidden();
  await expect(trigger).toBeFocused();
  await trigger.click();
  await menu.getByRole("link", { name: "发现课程" }).click();
  await expect(menu).toBeHidden();
  await expect(page).toHaveURL(/#discover$/);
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
