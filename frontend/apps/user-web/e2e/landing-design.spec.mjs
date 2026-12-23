import { expect, test } from "@playwright/test";
import { createAccountDouble } from "./support/fake-account-api.mjs";
import { createDiscoveryDouble } from "./support/fake-discovery-api.mjs";
import { createQaDouble } from "./support/fake-qa-api.mjs";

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
  await expect(
    page.getByRole("heading", { name: "边读边问，查看答案出处", level: 1 }),
  ).toBeVisible();
  await expect(page.getByRole("link", { name: "课笺首页", exact: true })).toBeVisible();
});

for (const [entry, target, heading] of [
  ["进入课程问答", "/qa", "问答"],
  ["进入学习空间", "/dashboard", "学习空间"],
]) {
  test(`首页示例「${entry}」登录后回到对应页面`, async ({ page }) => {
    await createAccountDouble().attach(page);
    await createDiscoveryDouble({ empty: true }).attach(page);
    await createQaDouble().attach(page);
    await page.goto("/");
    await expect(page.getByRole("figure", { name: "问答示例" })).toContainText(
      "同一时刻，哪里更热？",
    );
    await expect(page.getByRole("figure", { name: "学习记录示例" })).toContainText(
      "已浏览 3 / 4 节",
    );
    await page.getByRole("link", { name: entry }).click();
    await expect(page).toHaveURL(`/login?redirect=${encodeURIComponent(target)}`);
    await page.getByLabel("邮箱").fill("student@example.test");
    await page.getByLabel("密码").fill("mock-pass-1234");
    await page.getByRole("button", { name: "登录", exact: true }).click();
    await expect(page).toHaveURL(target);
    await expect(page.getByRole("heading", { name: heading, level: 1 })).toBeVisible();
  });
}
