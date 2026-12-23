import { expect } from "@playwright/test";

export async function expectBackHeading(page, name, heading, role = "link") {
  const back = page.getByRole(role, { name, exact: true });
  await expect(back).toHaveAttribute("title", name);
  await expect(back.locator("svg")).toBeVisible();
  const row = page.locator(".back-heading").filter({ has: back });
  const title = row.getByRole("heading", { name: heading, exact: true });
  await expect(title).toBeVisible();
  const [bounds, iconBox, titleBox] = await Promise.all([
    row.boundingBox(),
    back.boundingBox(),
    title.boundingBox(),
  ]);
  expect(iconBox.x).toBeCloseTo(bounds.x);
  expect(iconBox.x + iconBox.width).toBeLessThan(titleBox.x);
  expect(Math.abs(iconBox.y + iconBox.height / 2 - titleBox.y - titleBox.height / 2)).toBeLessThan(
    1,
  );
  expect(iconBox.width).toBe(36);
  expect(iconBox.height).toBe(36);
  return back;
}
