import { expect, test } from "@playwright/test";
import { createAccountDouble } from "./support/fake-account-api.mjs";
import {
  createLearningRecordsDouble,
  learningRecordsFixture,
} from "./support/fake-learning-records.mjs";
import { createReadingDouble, READING_IDS } from "./support/fake-reading-api.mjs";

async function start(page, records = learningRecordsFixture()) {
  const account = createAccountDouble();
  account.signInAs("student@example.test");
  const learning = createLearningRecordsDouble(records);
  await account.attach(page);
  await learning.attach(page);
  return { account, learning };
}

test("learning space resumes the latest valid section and orders recent visits by time", async ({
  page,
}) => {
  await start(page);
  const reading = createReadingDouble();
  await reading.attach(page);
  await page.goto("/dashboard");
  const resume = page.getByRole("region", { name: "继续学习" });
  await expect(resume.getByRole("link", { name: "继续学习" })).toHaveAttribute(
    "href",
    `/courses/${READING_IDS.courseId}/sections/${READING_IDS.sections.concept}`,
  );
  const recent = page.getByRole("region", { name: "最近浏览" });
  await expect(recent.getByRole("listitem").first()).toContainText("公开学习资料.pdf");
  await expect(page.locator(".personal-learning")).not.toContainText("完成");
  await resume.getByRole("link", { name: "继续学习" }).click();
  await expect(page.getByRole("heading", { name: "1.2 第一个概念", level: 1 })).toBeVisible();
});

test("independent materials use the authorized open entry only after a click", async ({ page }) => {
  await start(page);
  const opened = [];
  await page.context().route("**/api/v1/materials/*/open?**", (route) => {
    opened.push(new URL(route.request().url()));
    return route.fulfill({ contentType: "text/html", body: "Authorized material" });
  });
  await page.goto("/dashboard");
  await expect(page.getByRole("region", { name: "最近浏览" })).toBeVisible();
  expect(opened).toHaveLength(0);
  const popupPromise = page.waitForEvent("popup");
  await page.getByRole("link", { name: "公开学习资料.pdf" }).click();
  const popup = await popupPromise;
  await expect.poll(() => opened.length).toBe(1);
  expect(opened[0].searchParams.get("source")).toBe("DIRECT_LINK");
  expect(opened[0].searchParams.get("visitId")).toMatch(/^[0-9a-f-]{36}$/u);
  await popup.close();
});
