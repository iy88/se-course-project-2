import { expect, test } from "@playwright/test";
import { createAccountDouble } from "./support/fake-account-api.mjs";
import {
  cataloguePages,
  createDiscoveryDouble,
  pagedKeyword,
} from "./support/fake-discovery-api.mjs";
import { collectCourseSearches } from "./support/course-search.mjs";

test("the default catalogue stays filterable for keyword and directory requests", async ({
  page,
}) => {
  const account = createAccountDouble();
  await account.attach(page);
  await createDiscoveryDouble().attach(page);
  const searches = collectCourseSearches(page);

  await page.goto("/courses");
  await expect(page.locator(".course-card")).toHaveCount(7);
  await expect(page.locator(".search-summary")).toHaveText("本页 7 门课程（公开结果）");
  expect(searches).toHaveLength(1);

  await page.goto(`/courses?keyword=${encodeURIComponent("数据库")}`);
  await expect(page.locator(".course-card")).toHaveCount(1);
  await expect(page.locator(".search-summary")).toContainText("可翻 1 门课程");
  expect(searches).toHaveLength(2);
});

test("a caller-provided catalogue stays filterable for keyword and directory requests", async ({
  page,
}) => {
  const account = createAccountDouble();
  await account.attach(page);
  await createDiscoveryDouble({ catalogue: cataloguePages(3) }).attach(page);
  const searches = collectCourseSearches(page);

  await page.goto(`/courses?keyword=${encodeURIComponent(pagedKeyword)}`);
  await expect(page.locator(".course-card")).toHaveCount(3);
  await expect(page.locator(".search-summary")).toContainText("可翻 3 门课程");
  expect(searches).toHaveLength(1);

  await page.goto("/courses");
  await expect(page.locator(".course-card")).toHaveCount(3);
  await expect(page.locator(".search-summary")).toHaveText("本页 3 门课程（公开结果）");
  await expect(page.getByRole("button", { name: "数学基础" })).toBeVisible();
  expect(searches).toHaveLength(2);
});
