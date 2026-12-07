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

test("mobile exploration closes with Escape and opens a course category page", async ({ page }) => {
  await page.setViewportSize({ width: 390, height: 844 });
  await createAccountDouble().attach(page);
  await page.goto("/");
  const trigger = page.getByRole("button", { name: "探索" });
  const category = page.getByRole("link", { name: "计算机科学" });
  await trigger.click();
  await expect(category).toBeVisible();
  await page.keyboard.press("Tab");
  await expect(category).toBeFocused();
  await page.keyboard.press("Escape");
  await expect(category).toBeHidden();
  await expect(trigger).toBeFocused();
  await trigger.click();
  await category.click();
  await expect(page).toHaveURL(/\/courses\?category=computing$/);
  await expect(page.getByRole("heading", { name: "计算机科学", level: 1 })).toBeVisible();
  await expect(category).toBeHidden();

  await expect(page.getByRole("searchbox")).toHaveCount(0);
  const search = page.getByRole("button", { name: "打开课程搜索" });
  await search.click();
  const dialog = page.getByRole("dialog", { name: "搜索课程" });
  const input = dialog.getByRole("searchbox");
  await expect(input).toBeFocused();
  await expect
    .poll(() => dialog.evaluate((el) => getComputedStyle(el, "::backdrop").backdropFilter))
    .toBe("none");
  await page.mouse.click(10, 360);
  await expect(dialog).toBeHidden();
  await search.click();
  await input.fill("数据结构");
  await expect
    .poll(() => dialog.evaluate((el) => getComputedStyle(el, "::backdrop").backdropFilter))
    .toBe("blur(5px)");
  await page.mouse.click(10, 360);
  await expect(dialog).toBeVisible();
  await input.fill("");
  await expect
    .poll(() => dialog.evaluate((el) => getComputedStyle(el, "::backdrop").backdropFilter))
    .toBe("none");
  await page.mouse.click(10, 360);
  await expect(dialog).toBeHidden();
  await search.click();
  await input.fill("数据结构");
  await page.getByRole("button", { name: "搜索", exact: true }).click();
  await expect(dialog).toBeHidden();
  await expect(page.getByRole("heading", { name: "课程搜索", level: 1 })).toBeVisible();
  await expect(page.getByText("没有找到匹配的课程。")).toBeVisible();
  await page.getByRole("link", { name: "问答", exact: true }).click();
  await expect(page).toHaveURL(/\/questions$/);
  await expect(page.getByRole("heading", { name: "课程问答", level: 1 })).toBeVisible();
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
