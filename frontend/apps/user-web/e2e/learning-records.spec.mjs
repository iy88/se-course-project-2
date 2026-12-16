import { expect, test } from "@playwright/test";
import { createAccountDouble } from "./support/fake-account-api.mjs";
import {
  createLearningRecordsDouble,
  learningRecordsFixture,
} from "./support/fake-learning-records.mjs";
import { createReadingDouble, READING_IDS } from "./support/fake-reading-api.mjs";

const emptyRecords = () => ({
  courses: [],
  uncategorizedMaterials: [],
  uncategorizedQuestions: [],
});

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

test("material-only history can resume a visible section without a fake completion count", async ({
  page,
}) => {
  const records = learningRecordsFixture();
  records.courses[0].sections = [];
  await start(page, records);
  await page.goto("/dashboard");
  await expect(page.getByRole("link", { name: "继续学习", exact: true })).toHaveAttribute(
    "href",
    `/courses/${READING_IDS.courseId}/sections/${READING_IDS.sections.concept}`,
  );
  await expect(page.getByText("上次浏览的章节")).toBeVisible();
});

test("a removed section falls back to the current course directory", async ({ page }) => {
  const records = learningRecordsFixture();
  records.courses[0].sections = [];
  records.courses[0].materials[0].sectionId = null;
  await start(page, records);
  await page.goto("/dashboard");
  const resume = page.getByRole("region", { name: "继续学习" });
  await expect(resume.getByRole("link", { name: "返回课程目录" })).toHaveAttribute(
    "href",
    `/courses/${READING_IDS.courseId}`,
  );
  await expect(resume.getByRole("link", { name: "继续学习" })).toHaveCount(0);
});

test("empty, loading, and unavailable histories stay distinct and can be retried", async ({
  page,
}) => {
  const { learning } = await start(page, emptyRecords());
  const release = learning.holdNext();
  await page.goto("/dashboard");
  const panel = page.getByRole("region", { name: "我的学习" });
  await expect(panel.getByRole("status")).toHaveText("正在读取学习记录…");
  await expect(panel.getByText("暂无学习记录。")).toHaveCount(0);
  release();
  await expect(panel.getByText("暂无学习记录。")).toBeVisible();
  learning.state.failure = 503;
  await panel.getByRole("button", { name: "刷新记录" }).click();
  await expect(panel.getByRole("alert")).toContainText("学习记录暂不可用");
  await expect(panel.getByText("暂无学习记录。")).toHaveCount(0);
  learning.state.failure = null;
  learning.state.records = learningRecordsFixture();
  await panel.getByRole("button", { name: "重试学习记录" }).click();
  await expect(panel.getByRole("region", { name: "最近浏览" })).toBeVisible();
});

test("late history from the previous account never appears after an account switch", async ({
  page,
}) => {
  const { account, learning } = await start(page);
  const release = learning.holdNext();
  await page.goto("/dashboard");
  await expect.poll(() => learning.state.requests.length).toBeGreaterThanOrEqual(1);
  const requestsBeforeSwitch = learning.state.requests.length;
  account.signInAs("teacher@example.test");
  learning.state.records = emptyRecords();
  await page.evaluate(() => {
    const channel = new BroadcastChannel("p2-identity");
    channel.postMessage({ type: "signed-in", issuedAt: new Date().toISOString() });
    channel.close();
  });
  await expect(page.getByText("暂无学习记录。")).toBeVisible();
  await expect(page.getByRole("link", { name: "进入教师工作区" })).toBeVisible();
  release();
  await expect.poll(() => learning.state.requests.length).toBeGreaterThan(requestsBeforeSwitch);
  await expect(page.getByText("公开学习资料.pdf")).toHaveCount(0);
  await expect(page.getByRole("region", { name: "最近浏览" })).toHaveCount(0);
});

test("denied records show an authorization error and an expired session returns to login", async ({
  page,
}) => {
  const { account, learning } = await start(page);
  learning.state.failure = 403;
  await page.goto("/dashboard");
  const panel = page.getByRole("region", { name: "我的学习" });
  await expect(panel.getByRole("alert")).toContainText("当前账号无权查看学习记录");
  await expect(panel.getByText("暂无学习记录。")).toHaveCount(0);
  learning.state.failure = 401;
  account.state.signedInEmail = null;
  await panel.getByRole("button", { name: "刷新记录" }).click();
  await expect(page).toHaveURL(new RegExp("/login", "u"));
  await expect(page.getByRole("region", { name: "最近浏览" })).toHaveCount(0);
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

for (const width of [320, 390, 768, 1280, 1920]) {
  test(`personal learning stays readable at ${width}px`, async ({ page }) => {
    await page.setViewportSize({ width, height: 900 });
    const records = learningRecordsFixture();
    records.courses[0].title = "数据结构与算法的学习记录".repeat(8);
    await start(page, records);
    await page.goto("/dashboard");
    await expect(page.getByRole("region", { name: "最近浏览" })).toBeVisible();
    await expect(page.getByRole("link", { name: "继续学习", exact: true })).toBeVisible();
    expect(
      await page.evaluate(() => document.documentElement.scrollWidth <= window.innerWidth),
    ).toBe(true);
  });
}
