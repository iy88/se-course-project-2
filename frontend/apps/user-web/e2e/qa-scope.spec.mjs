import { expect, test } from "@playwright/test";
import { createReadingDouble, READING_IDS } from "./support/fake-reading-api.mjs";
import { QA_IDS } from "./support/fake-qa-api.mjs";
import { setupQaPage as setup } from "./support/setup-qa-page.mjs";

test("课程和小节问答在首条消息前显示来源，刷新保留来源，新建问答清除来源", async ({ page }) => {
  const { qa } = await setup(page);
  const reading = createReadingDouble();
  await reading.attach(page);
  const course = READING_IDS.courseId;
  const section = READING_IDS.sections.concept;
  const welcome = page.locator(".qa-welcome");
  await page.goto(`/qa?courseId=${course}`);
  await expect(welcome).toContainText("课程问答");
  const scope = page.locator(".qa-retrieval-scope");
  await expect(scope).toHaveText("本会话检索范围：本课程全部资料与章节正文");
  await expect(welcome.getByRole("heading")).toHaveText("数据结构示例课");
  await expect(page.locator(".qa-topbar-left > :first-child")).toHaveAccessibleName("返回课程");
  await expect(page.getByRole("link", { name: "返回课程" })).toHaveAttribute(
    "href",
    `/courses/${course}`,
  );
  await page.goto(`/qa?courseId=${course}&sectionId=${section}`);
  await expect(welcome).toContainText("小节问答");
  await expect(scope).toHaveText("本会话检索范围：本小节正文与资料");
  await expect(welcome.getByRole("heading")).toHaveText("1.2 第一个概念");
  await page.reload();
  await expect(welcome).toContainText("数据结构示例课");
  await expect(page.getByRole("link", { name: "返回小节" })).toHaveAttribute(
    "href",
    `/courses/${course}/sections/${section}`,
  );
  await page.getByRole("link", { name: "新建问答" }).click();
  await expect(welcome.getByRole("heading")).toHaveText("有什么可以帮你？");
  await expect(scope).toHaveText("本会话检索范围：全部可用课程资料");
  await expect(page.locator(".qa-origin-link")).toHaveCount(0);
  expect(qa.state.requests.some((item) => item.method === "POST")).toBe(false);
  expect(reading.visitCalls).toHaveLength(0);
});

test("小节内资料问答首问传入来源节与资料标识，后续采用会话标题", async ({ page }) => {
  const { qa } = await setup(page);
  const reading = createReadingDouble();
  await reading.attach(page);
  const courseId = READING_IDS.courseId;
  const sectionId = READING_IDS.sections.concept;
  const materialVersionId = READING_IDS.materialVersions.image;
  const entry = `/qa?courseId=${courseId}&sectionId=${sectionId}&materialVersionId=`;
  await page.goto(entry + READING_IDS.materialVersions.pdf);
  const welcome = page.locator(".qa-welcome");
  await expect(welcome).toContainText("暂时无法显示来源名称");
  const scope = page.locator(".qa-retrieval-scope");
  await expect(scope).toHaveText("本会话检索范围：当前资料与来源小节正文");
  await expect(page.getByRole("link", { name: "返回小节" })).toHaveCount(0);
  await page.setViewportSize({ width: 375, height: 740 });
  await page.goto(entry + materialVersionId);
  await expect(welcome.getByRole("heading")).toHaveText("示意图");
  await expect(welcome).toContainText("资料问答");
  await expect(scope).toBeInViewport({ ratio: 1 });
  await expect(welcome).toContainText("1.2 第一个概念");
  await expect(welcome).toContainText("数据结构示例课");
  await expect(page.getByRole("link", { name: "返回小节" })).toHaveAttribute(
    "href",
    `/courses/${courseId}/sections/${sectionId}`,
  );
  expect(reading.materialOpenRequests).toHaveLength(0);
  expect(reading.visitCalls).toHaveLength(0);
  expect(qa.state.requests.some((item) => item.method === "POST")).toBe(false);
  await page.getByRole("textbox", { name: "输入问题" }).fill("请解释图中的标记");
  await page.getByRole("button", { name: "发送", exact: true }).click();
  await expect(page.locator(".qa-topbar h1")).toHaveText("请解释图中的标记");
  await expect(page.locator(".qa-origin-line")).toContainText("示例资料");
  await expect(scope).toHaveText("本会话检索范围：当前资料与来源小节正文");
  await expect(page.getByRole("link", { name: "返回小节" })).toHaveAttribute(
    "href",
    `/courses/${courseId}/sections/${sectionId}`,
  );
  expect(
    qa.state.requests.find(
      (item) => item.method === "POST" && item.pathname === "/api/v1/qa/sessions",
    ).body,
  ).toEqual({ origin: "MATERIAL", courseId, sectionId, materialVersionId });
});

test("历史问答等会话入口返回再显示检索范围，追问沿用原范围", async ({ page }) => {
  const { qa } = await setup(page);
  const release = qa.holdGetSession();
  await page.goto(`/qa/${QA_IDS.session}`);
  const input = page.getByRole("textbox", { name: "输入问题" });
  const scope = page.locator(".qa-retrieval-scope");
  await expect(input).toBeDisabled();
  await expect(scope).toHaveCount(0);
  release();
  await expect(input).toHaveAccessibleDescription("本会话检索范围：本课程全部资料与章节正文");
  await expect(scope).toHaveAttribute("title", /跨课程检索，请新建问答/);
  await input.fill("能举个例子吗？");
  await page.getByRole("button", { name: "发送", exact: true }).click();
  await expect(page.getByText("能举个例子吗？").first()).toBeVisible();
  await expect(scope).toHaveText("本会话检索范围：本课程全部资料与章节正文");
  await expect(scope).toBeInViewport({ ratio: 1 });
});

test("资料问答必须带课程，无来源节时使用课程范围", async ({ page }) => {
  const { qa } = await setup(page);
  await createReadingDouble().attach(page);
  const materialVersionId = READING_IDS.materialVersions.image;
  await page.goto(`/qa?materialVersionId=${materialVersionId}`);
  await expect(page.getByRole("heading", { name: "会话不存在" })).toBeVisible();
  await expect(page.locator(".qa-composer")).toHaveCount(0);
  const courseId = READING_IDS.courseId;
  await page.goto(`/qa?courseId=${courseId}&materialVersionId=${materialVersionId}`);
  await expect(page.locator(".qa-retrieval-scope")).toHaveText(
    "本会话检索范围：本课程全部资料与章节正文",
  );
  await page.getByRole("textbox", { name: "输入问题" }).fill("总结这门课");
  await page.getByRole("button", { name: "发送", exact: true }).click();
  await expect(page.locator(".qa-origin-line")).toContainText("示例资料");
  await expect(page.locator(".qa-retrieval-scope")).toHaveText(
    "本会话检索范围：本课程全部资料与章节正文",
  );
  expect(
    qa.state.requests.find(
      (item) => item.method === "POST" && item.pathname === "/api/v1/qa/sessions",
    ).body,
  ).toEqual({ origin: "MATERIAL", courseId, materialVersionId });
});
