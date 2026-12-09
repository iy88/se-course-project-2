import { expect } from "@playwright/test";

export function accountMenuTrigger(page, displayName) {
  return page.getByRole("button", { name: `账号菜单：${displayName}` });
}

/** Opens the account menu the way a mouse user reaches it, then returns the popover. */
export async function openAccountMenu(page, displayName) {
  await accountMenuTrigger(page, displayName).hover();
  const popover = page.locator(".account-popover");
  await expect(popover).toBeVisible();
  return popover;
}

export async function signOut(page, displayName) {
  const popover = await openAccountMenu(page, displayName);
  await popover.getByRole("button", { name: "退出登录" }).click();
}
