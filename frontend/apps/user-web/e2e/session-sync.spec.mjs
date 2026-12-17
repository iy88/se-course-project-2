import { expect, test } from "@playwright/test";
import { createAccountDouble } from "./support/fake-account-api.mjs";
import { signOut } from "./support/session.mjs";

test("a sign-out in one tab re-verifies and clears the other tab", async ({ context }) => {
  const first = await context.newPage();
  const second = await context.newPage();
  const account = createAccountDouble();
  await account.attach(first);
  await account.attach(second);
  account.signInAs("student@example.test");

  await first.goto("/dashboard");
  await second.goto("/account");
  await expect(first.getByRole("heading", { name: "学习空间", level: 1 })).toBeVisible();
  await expect(second.getByRole("main").getByText("示例学生")).toBeVisible();

  await signOut(second, "示例学生");

  await expect(first).toHaveURL(/\/login\?redirect=%2Fdashboard$/);
  await expect(first.getByRole("heading", { name: "登录", level: 1 })).toBeVisible();
  await expect(first.getByRole("main")).not.toContainText("示例学生");
});
