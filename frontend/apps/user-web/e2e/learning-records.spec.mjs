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
  const resumeLink = resume.getByRole("link", { name: /数据结构示例课/ });
  await expect(resumeLink).toHaveAttribute(
    "href",
    `/courses/${READING_IDS.courseId}/sections/${READING_IDS.sections.concept}`,
  );
  const recent = page.getByRole("region", { name: "最近浏览" });
  await expect(recent.getByRole("listitem").first()).toContainText("公开学习资料.pdf");
  const recentLinkDecorations = await recent
    .locator(".learning-recent-title a")
    .evaluateAll((links) => links.map((link) => getComputedStyle(link).textDecorationLine));
  expect(recentLinkDecorations.length).toBeGreaterThan(0);
  expect(recentLinkDecorations).not.toContain("underline");
  await expect(page.locator(".personal-learning")).not.toContainText("完成");
  await resumeLink.click();
  await expect(page.getByRole("heading", { name: "1.2 第一个概念", level: 1 })).toBeVisible();
});

test("independent materials use the authorized open entry only after a click", async ({ page }) => {
  await start(page);
  const reading = createReadingDouble();
  await reading.attach(page);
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

test("learning space keeps the three most recent courses with section progress", async ({
  page,
}) => {
  const records = learningRecordsFixture();
  records.courses.push(
    {
      courseId: "aaaaaaaa-aaaa-4aaa-8aaa-000000000002",
      title: "最新的课程",
      visitedAt: "2026-12-16T09:00:00Z",
      sections: [
        {
          sectionId: READING_IDS.sections.start,
          title: "1.1 准备开始",
          visitedAt: "2026-12-16T09:00:00Z",
        },
      ],
      materials: [],
    },
    {
      courseId: "aaaaaaaa-aaaa-4aaa-8aaa-000000000003",
      title: "中间的课程",
      visitedAt: "2026-12-15T13:00:00Z",
      sections: [
        READING_IDS.sections.start,
        READING_IDS.sections.concept,
        READING_IDS.sections.advanced,
      ].map((sectionId) => ({
        sectionId,
        title: "已浏览的章节",
        visitedAt: "2026-12-15T13:00:00Z",
      })),
      materials: [],
    },
    {
      courseId: "aaaaaaaa-aaaa-4aaa-8aaa-000000000004",
      title: "更早的课程",
      visitedAt: "2026-12-13T09:00:00Z",
      sections: [],
      materials: [],
    },
  );
  await start(page, records);
  const reading = createReadingDouble();
  await reading.attach(page);
  await page.goto("/dashboard");
  const resume = page.getByRole("region", { name: "继续学习" });
  const cards = resume.getByRole("listitem");
  await expect(cards).toHaveCount(3);
  await expect(cards.nth(0)).toContainText("最新的课程");
  await expect(cards.nth(0).getByRole("link")).toHaveAttribute(
    "href",
    `/courses/aaaaaaaa-aaaa-4aaa-8aaa-000000000002/sections/${READING_IDS.sections.start}`,
  );
  await expect(cards.nth(1)).toContainText("中间的课程");
  await expect(cards.nth(2)).toContainText("数据结构示例课");
  await expect(resume).not.toContainText("更早的课程");
  await expect(cards.nth(0)).toContainText("已浏览 1 / 4 节");
  await expect(cards.nth(1)).toContainText("已浏览 3 / 4 节");
  await expect(cards.nth(2)).toContainText("已浏览 2 / 4 节");
  await expect(cards.nth(1).getByRole("progressbar", { name: "章节进度" })).toHaveAttribute(
    "aria-valuenow",
    "3",
  );
});
