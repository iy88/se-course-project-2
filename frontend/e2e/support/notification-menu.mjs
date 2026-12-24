import { expect } from "@playwright/test";

function accountMenuTrigger(page) {
  return page.getByRole("button", { name: /^账号菜单/ });
}

async function openMenuAndCheckCount(page, count) {
  const trigger = accountMenuTrigger(page);
  await expect(trigger.locator(".account-unread-dot")).toHaveCount(count > 0 ? 1 : 0);
  await trigger.press("Enter");
  const link = page.locator(".account-popover").getByRole("link", { name: /站内通知/ });
  if (count > 0) {
    await expect(link).toContainText(`未读 ${count} 条`);
  } else {
    await expect(link).toHaveText("站内通知");
  }
  return link;
}

export async function expectMenuUnreadCount(page, count) {
  await openMenuAndCheckCount(page, count);
  await accountMenuTrigger(page).press("Escape");
}

export async function openNotificationsFromMenu(page, count) {
  const link = await openMenuAndCheckCount(page, count);
  await link.click();
  await expect(page.getByRole("heading", { name: "站内通知", level: 1 })).toBeVisible();
  await expect(accountMenuTrigger(page)).toHaveAttribute("aria-expanded", "false");
}
