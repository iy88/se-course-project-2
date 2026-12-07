import { expect } from "@playwright/test";

export const ADMIN_EMAIL = "admin@example.test";
export const STUDENT_EMAIL = "student@example.test";
export const DISABLED_EMAIL = "disabled@example.test";
export const PASSWORD = "mock-pass-1234";

export const APPLICATION_BASE = "/teacher-applications";
export const ACCOUNTS_BASE = "/accounts";

/**
 * Fills and submits the management sign-in form. `navigate: false` keeps the address the browser
 * already opened, which is required when the test checks the post sign-in restore of that address.
 */
export async function signIn(
  page,
  { email = ADMIN_EMAIL, password = PASSWORD, navigate = true } = {},
) {
  if (navigate) {
    await page.goto("/sign-in");
  }
  await page.getByLabel("邮箱").fill(email);
  await page.getByLabel("密码").fill(password);
  await page.getByRole("button", { name: "登录" }).click();
}

export async function expectAccountList(page) {
  await expect(page.getByRole("heading", { name: "账号", level: 2 })).toBeVisible();
  await expect(page.locator("table.table")).toBeVisible();
}

/** Records whether a management table ever became visible, to catch a refused page flashing it. */
export async function watchForManagementContent(page) {
  await page.addInitScript(() => {
    window.__managementContentSeen = false;
    new MutationObserver(() => {
      if (document.querySelector("table.table, .app-nav")) {
        window.__managementContentSeen = true;
      }
    }).observe(document, { childList: true, subtree: true });
  });
}

export async function managementContentSeen(page) {
  return page.evaluate(() => window.__managementContentSeen === true);
}
