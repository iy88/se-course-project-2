import { expect } from "@playwright/test";

function accountMenuTrigger(page) {
  return page.getByRole("button", { name: /^账号菜单/ });
}

function headerNotificationLink(page) {
  return page.locator(".account-popover").getByRole("link", { name: /站内通知/ });
}

export async function expectMenuUnreadCount(page, count) {
  const trigger = accountMenuTrigger(page);
  await expect(trigger.locator(".account-unread-dot")).toHaveCount(count > 0 ? 1 : 0);
  await trigger.press("Enter");
  if (count > 0) {
    await expect(headerNotificationLink(page)).toContainText(`未读 ${count} 条`);
  } else {
    await expect(headerNotificationLink(page)).toHaveText("站内通知");
  }
  await trigger.press("Escape");
}
