import { expectBackHeading } from "../../../e2e/support/back-heading.mjs";
import { expect, test } from "@playwright/test";
import { createCourseAuthoringDouble } from "./support/course-authoring-api.mjs";
import { createAccountDouble } from "./support/fake-account-api.mjs";
import { showSource, signIn } from "./support/course-editor.mjs";

function beforeUnloadBlocked(page) {
  return page.evaluate(() => {
    const event = new Event("beforeunload", { cancelable: true });
    window.dispatchEvent(event);
    return event.defaultPrevented;
  });
}

async function openCourse(page, name) {
  await page.goto("/teacher");
  await expect(page.getByRole("heading", { name: "教师工作区", level: 1 })).toBeVisible();
  await page
    .locator(".course-row", { hasText: name })
    .getByRole("button", { name: "编辑课程" })
    .click();
  await expect(page).toHaveURL(/\/teacher\/courses\/[0-9a-f-]+$/);
  await expect(page.getByRole("heading", { name, level: 2 })).toBeVisible();
}

async function openSectionWorkspace(page) {
  await page.getByRole("tab", { name: "目录结构" }).click();
  await page.getByRole("link", { name: "小节正文" }).first().click();
  await expect(page).toHaveURL(/\/sections\/[0-9a-f-]+$/);
  await showSource(page);
}

function courseTree(page) {
  return page.getByRole("navigation", { name: "章节目录" });
}

test("列表、创建课程与草稿各编辑区可用", async ({ page }) => {
  const account = createAccountDouble();
  await account.attach(page);
  const courses = createCourseAuthoringDouble();
  await courses.attach(page);
  await signIn(page);

  await page.goto("/teacher");
  await expect(page.getByText("示例课程", { exact: true })).toBeVisible();
  await expect(page.getByText("已上线课程", { exact: true })).toBeVisible();

  const activeTab = page
    .getByRole("navigation", { name: "教师工作区" })
    .getByRole("link", { name: "课程", exact: true });
  await expect(activeTab).toHaveCSS("background-color", "rgba(0, 0, 0, 0)");
  await expect(activeTab).toHaveCSS("border-bottom-width", "2px");
  await expect(activeTab).toHaveCSS("font-weight", "600");

  // Create a course and enter its draft editor.
  await page.getByRole("button", { name: "创建课程" }).click();
  await page.getByLabel("课程名称", { exact: true }).fill("全新课程");
  await page.locator("form").getByRole("button", { name: "创建课程" }).click();
  await expect(page.getByRole("heading", { name: "全新课程", level: 2 })).toBeVisible();
  await expect(page.getByText(/草稿版本 1/)).toBeVisible();
  await expectBackHeading(page, "返回课程列表", "全新课程", "button");
  await page.getByRole("button", { name: "返回课程列表" }).click();

  courses.state.drafts.get(courses.courseIds.draft).maintainers.push({
    accountId: "00000000-0000-4000-8000-000000000003",
    displayName: "同名教师",
    email: "second@example.test",
  });
  await openCourse(page, "示例课程");
  await expect(
    page.getByText("维护人：示例教师（teacher@example.test）、同名教师（second@example.test）"),
  ).toBeVisible();

  // Metadata with draftRevision.
  await page.getByLabel("课程名称", { exact: true }).fill("示例课程（修订）");
  await page.getByRole("button", { name: "保存课程信息" }).click();
  await expect(page.getByText("课程信息已保存。")).toBeVisible();
  await expect(page.getByText(/草稿版本 4/)).toBeVisible();
  await expect(page.getByRole("heading", { name: "示例课程（修订）", level: 2 })).toBeVisible();

  // TOC add/edit/reorder/delete and save.
  await page.getByRole("tab", { name: "目录结构" }).click();
  await page.getByRole("button", { name: "添加小节" }).click();
  await page.getByLabel("小节 1.3").fill("第三节");
  await page.getByRole("button", { name: "保存目录结构" }).click();
  await expect(page.getByText("目录结构已保存。")).toBeVisible();
  await expect(page.getByLabel("小节 1.3")).toHaveValue("第三节");

  // Section Markdown source + safe preview + reference marker in its own route.
  await openSectionWorkspace(page);
  const markdown = page.getByLabel("Markdown 源码");
  await expect(markdown).toHaveValue(/欢迎/);
  await markdown.fill('## 欢迎\n\n- 条目一\n\n::material{ref="r1"}\n');
  await page.getByRole("button", { name: "预览" }).click();
  await expect(page.locator(".markdown-preview")).toContainText("条目一");
  await expect(page.locator(".markdown-material-card")).toContainText("图片");
  await page.getByRole("button", { name: "保存小节正文" }).click();
  await expect(page.getByText("小节正文已保存。")).toBeVisible();

  await page.getByRole("link", { name: "课程设置" }).click();
  // Taxonomy selection + new tag + rename proposal.
  await page.getByRole("tab", { name: "分类与标签" }).click();
  await page.getByLabel("课程分类").selectOption({ label: "计算机基础" });
  await page.getByLabel("分类「计算机基础」改名提案").fill("计算机科学");
  await page.getByRole("checkbox", { name: /算法/ }).check();
  await page.getByLabel("新建标签提案").fill("新主题");
  await page.getByRole("button", { name: "添加新标签" }).click();
  await page.getByRole("button", { name: "保存分类与标签" }).click();
  await expect(page.getByText("分类与标签已保存。")).toBeVisible();

  // Submit and withdraw review.
  await page.getByRole("tab", { name: "审核与发布" }).click();
  await page.getByLabel(/送审说明/).fill("请审核");
  await page.getByRole("button", { name: "提交首次上线审核" }).click();
  await expect(page.getByText("审核申请已提交。")).toBeVisible();
  await expect(page.getByText(/待审核申请：首次上线/)).toBeVisible();
  await page.getByRole("button", { name: "撤回申请" }).click();
  await expect(page.getByText(/申请已撤回/)).toBeVisible();
});

test("课程封面可上传、预览并移除", async ({ page }) => {
  const account = createAccountDouble();
  await account.attach(page);
  const courses = createCourseAuthoringDouble();
  await courses.attach(page);
  await signIn(page);
  const courseId = courses.courseIds.draft;
  await page.goto(`/teacher/courses/${courseId}`);
  await expect(page.getByText("尚未设置课程封面")).toBeVisible();

  const png = Buffer.from(
    "iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAQAAAC1HAwCAAAAC0lEQVR42mNk+A8AAQUBAScY42YAAAAASUVORK5CYII=",
    "base64",
  );
  await page.getByLabel("课程封面文件").setInputFiles({
    name: "cover.png",
    mimeType: "image/png",
    buffer: png,
  });
  await expect(page.getByText("课程封面已更新。")).toBeVisible();
  await expect(page.getByAltText("当前课程封面")).toBeVisible();
  expect(courses.state.drafts.get(courseId).cover).toMatch(/\/covers\//);
  expect(courses.state.drafts.get(courseId).draftRevision).toBe(4);

  await page.getByRole("button", { name: "移除封面" }).click();
  await expect(page.getByText("课程封面已移除。")).toBeVisible();
  await expect(page.getByAltText("当前课程封面")).toHaveCount(0);
  expect(courses.state.drafts.get(courseId).cover).toBeNull();
  expect(courses.state.drafts.get(courseId).draftRevision).toBe(5);
});

test("课程没有绑定资料时只显示一条空状态", async ({ page }) => {
  await createAccountDouble().attach(page);
  await createCourseAuthoringDouble().attach(page);
  await signIn(page);
  await openCourse(page, "已上线课程");
  await page.getByRole("tab", { name: "资料绑定" }).click();
  const panel = page.getByRole("region", { name: "资料绑定" });
  await expect(panel.getByText("暂无资料绑定。")).toBeVisible();
  await expect(panel.getByText("课程草稿尚未绑定资料。")).toHaveCount(0);
});

test("教师端在资料 PUT 响应丢失后确认原票据并绑定资料", async ({ page }) => {
  await createAccountDouble().attach(page);
  const courses = createCourseAuthoringDouble();
  await courses.attach(page);
  const courseId = courses.courseIds.draft;
  const { materialId, fileName, mediaType } = courses.materials[1];
  const fileId = "44444444-4444-4444-8444-444444444441";
  const uploadId = "44444444-4444-4444-8444-444444444442";
  const putUrl = "https://storage.example.test/teacher-material.pdf";
  const requiredHeaders = { "content-type": mediaType };
  let putCount = 0;
  await page.route(`**/courses/${courseId}/draft/materials`, async (route) => {
    expect(route.request().headers()["idempotency-key"]).toBeTruthy();
    await route.fulfill({
      status: 201,
      json: {
        materialId,
        versionId: fileId,
        upload: {
          fileId,
          uploadId,
          fileName,
          putUrl,
          requiredHeaders,
          expiresAt: "2030-01-01T00:00:00Z",
        },
      },
    });
  });
  await page.route(putUrl, async (route) => {
    if (route.request().method() === "OPTIONS") {
      await route.fulfill({
        status: 204,
        headers: {
          "access-control-allow-origin": "*",
          "access-control-allow-methods": "PUT",
          "access-control-allow-headers": "content-type",
        },
      });
      return;
    }
    expect(route.request().method()).toBe("PUT");
    putCount += 1;
    await route.abort("connectionreset");
  });
  await page.route(`**/material-files/${fileId}/confirm`, async (route) => {
    expect(putCount).toBe(1);
    expect(route.request().postDataJSON()).toEqual({ uploadId });
    await route.fulfill({
      json: { fileId, objectId: uploadId, uploadState: "CONFIRMED", extractionState: "WAITING" },
    });
  });

  await signIn(page);
  await openCourse(page, "示例课程");
  await page.getByRole("tab", { name: "资料绑定" }).click();
  await expect(page.getByText("仍被小节正文引用的绑定不能移除。")).toBeVisible();
  await page.getByRole("button", { name: "添加资料" }).click();
  const dialog = page.getByRole("dialog");
  await dialog.getByRole("tab", { name: "新建资料并上传" }).click();
  await dialog.getByLabel("资料名称").fill(fileName);
  await dialog
    .locator('input[type="file"]')
    .setInputFiles({ name: fileName, mimeType: mediaType, buffer: Buffer.from("sample PDF") });
  await dialog.getByRole("button", { name: "上传并确认" }).click();
  await expect(dialog).toHaveCount(0);
  await expect
    .poll(() =>
      courses.state.drafts.get(courseId).bindings.some((item) => item.materialId === materialId),
    )
    .toBe(true);
});

test("草稿展示等待生效的共享资料版本并支持新建资料入口", async ({ page }) => {
  const account = createAccountDouble();
  await account.attach(page);
  const courses = createCourseAuthoringDouble();
  const sample = courses.materials[0];
  courses.setMaterialStates([
    {
      materialId: sample.materialId,
      materialName: sample.fileName,
      targetVersionNo: 2,
      targetVersionStatus: "PENDING_REVIEW",
      targetFileUploadState: "CONFIRMED",
      targetFileExtractionState: "WAITING",
      bindable: true,
      maintainedByActor: true,
      shared: true,
      waitingForTargetVersion: true,
    },
  ]);
  await courses.attach(page);
  await signIn(page);
  await openCourse(page, "示例课程");

  await page.getByRole("tab", { name: "资料绑定" }).click();
  const panel = page.locator('section[aria-label="课程资料"]');
  await expect(panel).toContainText("多课程共享");
  await expect(panel).toContainText("第 2 版");
  await expect(panel).toContainText("等待提取");
  await expect(panel).toContainText("正在等待生效");

  await page.getByRole("button", { name: "添加资料" }).click();
  const dialog = page.getByRole("dialog");
  await dialog.getByRole("tab", { name: "新建资料并上传" }).click();
  await dialog.getByRole("button", { name: "上传并确认" }).click();
  await expect(dialog.getByRole("alert")).toContainText("请填写资料名称。");
  await dialog.getByLabel("资料名称").fill("新上传讲义");
  await dialog.getByRole("button", { name: "上传并确认" }).click();
  await expect(dialog.getByRole("alert")).toContainText("请选择要上传的文件。");
  await dialog.getByRole("button", { name: "关闭" }).click();

  await page.getByRole("tab", { name: "审核与发布" }).click();
  const review = page.locator('section[aria-label="随课程送审的资料版本"]');
  await expect(review).toContainText("正在等待生效");
  await expect(page.getByRole("button", { name: "提交首次上线审核" })).toBeDisabled();
});

test("审核与发布按联合送审前置分组并展示等待与阻塞项", async ({ page }) => {
  const account = createAccountDouble();
  await account.attach(page);
  const courses = createCourseAuthoringDouble();
  const [reused, joint, shared, occupied, unconfirmed] = courses.materials;
  courses.bindAllMaterials();
  courses.setMaterialStates([
    {
      materialId: shared.materialId,
      materialName: shared.fileName,
      targetVersionNo: 2,
      targetVersionStatus: "PENDING_REVIEW",
      targetFileUploadState: "CONFIRMED",
      targetFileExtractionState: "WAITING",
      bindable: true,
      maintainedByActor: true,
      shared: true,
      waitingForTargetVersion: true,
    },
    {
      materialId: joint.materialId,
      materialName: joint.fileName,
      targetVersionNo: 2,
      targetVersionStatus: "EDITING",
      targetFileUploadState: "CONFIRMED",
      targetFileExtractionState: "READY",
      bindable: true,
      maintainedByActor: true,
      shared: false,
      waitingForTargetVersion: false,
    },
    {
      materialId: reused.materialId,
      materialName: reused.fileName,
      targetVersionNo: 1,
      targetVersionStatus: "AVAILABLE",
      targetFileUploadState: "CONFIRMED",
      targetFileExtractionState: "READY",
      bindable: true,
      maintainedByActor: true,
      shared: false,
      waitingForTargetVersion: false,
    },
    {
      materialId: occupied.materialId,
      materialName: occupied.fileName,
      targetVersionNo: 2,
      targetVersionStatus: "PENDING_REVIEW",
      targetFileUploadState: "CONFIRMED",
      targetFileExtractionState: "READY",
      bindable: true,
      maintainedByActor: true,
      shared: false,
      waitingForTargetVersion: false,
    },
    {
      materialId: unconfirmed.materialId,
      materialName: unconfirmed.fileName,
      targetVersionNo: 1,
      targetVersionStatus: "EDITING",
      targetFileUploadState: "ISSUED",
      targetFileExtractionState: "WAITING",
      bindable: false,
      maintainedByActor: true,
      shared: false,
      waitingForTargetVersion: false,
    },
  ]);
  await courses.attach(page);
  await signIn(page);
  await openCourse(page, "示例课程");
  await page.getByRole("tab", { name: "审核与发布" }).click();

  const review = page.locator('section[aria-label="随课程送审的资料版本"]');
  const jointGroup = review.locator('section[aria-label="本次随课程送审"]');
  const reusedGroup = review.locator('section[aria-label="沿用已上线版本"]');
  const blockedGroup = review.locator('section[aria-label="暂不能随课程送审"]');

  await expect(jointGroup).toBeVisible();
  await expect(reusedGroup).toBeVisible();
  await expect(blockedGroup).toBeVisible();
  await expect(jointGroup).toContainText("课程讲义.pdf");
  await expect(jointGroup).toContainText("将随课程审核联合送审该资料版本。");
  await expect(jointGroup).not.toContainText("示意图.png");
  await expect(jointGroup).not.toContainText("练习数据.zip");
  await expect(reusedGroup).toContainText("示意图.png");
  await expect(reusedGroup).toContainText("复用当前已上线版本，不随本次课程重新审核。");
  await expect(blockedGroup).toContainText("练习数据.zip");
  await expect(blockedGroup).toContainText("共享资料《练习数据.zip》第 2 版正在等待生效");
  await expect(blockedGroup).toContainText("独立审核");
  await expect(blockedGroup).toContainText("不可用图片.png");
  await expect(blockedGroup).toContainText("另一审核流程占用");
  await expect(blockedGroup).toContainText("受限资料.pdf");
  await expect(blockedGroup).toContainText("尚未完成上传确认");
  await expect(page.getByRole("button", { name: "提交联合审核" })).toBeDisabled();

  await page.getByRole("tab", { name: "资料绑定" }).click();
  const manage = page.locator('section[aria-label="课程资料"]');
  await expect(manage).toContainText("课程讲义.pdf");
  await expect(manage).toContainText("示意图.png");
  await expect(manage).toContainText("正在等待生效");
  await expect(manage.locator('section[aria-label="本次随课程送审"]')).toHaveCount(0);
});

test("无阻塞时联合资料与沿用资料同屏分组并可提交联合审核", async ({ page }) => {
  const account = createAccountDouble();
  await account.attach(page);
  const courses = createCourseAuthoringDouble();
  const [reused, joint, shared] = courses.materials;
  courses.bindAllMaterials();
  courses.setMaterialStates([
    {
      materialId: shared.materialId,
      materialName: shared.fileName,
      targetVersionNo: 1,
      targetVersionStatus: "AVAILABLE",
      targetFileUploadState: "CONFIRMED",
      targetFileExtractionState: "READY",
      bindable: true,
      maintainedByActor: true,
      shared: true,
      waitingForTargetVersion: false,
    },
    {
      materialId: joint.materialId,
      materialName: joint.fileName,
      targetVersionNo: 2,
      targetVersionStatus: "EDITING",
      targetFileUploadState: "CONFIRMED",
      targetFileExtractionState: "READY",
      bindable: true,
      maintainedByActor: true,
      shared: false,
      waitingForTargetVersion: false,
    },
    {
      materialId: reused.materialId,
      materialName: reused.fileName,
      targetVersionNo: 1,
      targetVersionStatus: "AVAILABLE",
      targetFileUploadState: "CONFIRMED",
      targetFileExtractionState: "READY",
      bindable: true,
      maintainedByActor: true,
      shared: false,
      waitingForTargetVersion: false,
    },
    {
      materialId: courses.materials[3].materialId,
      materialName: courses.materials[3].fileName,
      targetVersionNo: 1,
      targetVersionStatus: "AVAILABLE",
      targetFileUploadState: "CONFIRMED",
      targetFileExtractionState: "READY",
      bindable: true,
      maintainedByActor: true,
      shared: false,
      waitingForTargetVersion: false,
    },
    {
      materialId: courses.materials[4].materialId,
      materialName: courses.materials[4].fileName,
      targetVersionNo: 1,
      targetVersionStatus: "AVAILABLE",
      targetFileUploadState: "CONFIRMED",
      targetFileExtractionState: "READY",
      bindable: true,
      maintainedByActor: true,
      shared: false,
      waitingForTargetVersion: false,
    },
  ]);
  await courses.attach(page);
  await signIn(page);
  await openCourse(page, "示例课程");
  await page.getByRole("tab", { name: "审核与发布" }).click();

  const review = page.locator('section[aria-label="随课程送审的资料版本"]');
  const jointGroup = review.locator('section[aria-label="本次随课程送审"]');
  const reusedGroup = review.locator('section[aria-label="沿用已上线版本"]');
  await expect(jointGroup).toContainText("课程讲义.pdf");
  await expect(jointGroup).not.toContainText("示意图.png");
  await expect(reusedGroup).toContainText("示意图.png");
  await expect(reusedGroup).toContainText("练习数据.zip");
  await expect(review.locator('section[aria-label="暂不能随课程送审"]')).toHaveCount(0);
  const submit = page.getByRole("button", { name: "提交联合审核" });
  await expect(submit).toBeEnabled();
  await submit.click();
  await expect(page.getByText("审核申请已提交。")).toBeVisible();
  await expect(
    page
      .getByRole("region", { name: "已随本课程送审" })
      .getByText("该版本已随本课程送审，正在等待审核。"),
  ).toBeVisible();
  await expect(page.getByText(/被另一审核流程占用/)).toHaveCount(0);
});

test("未保存的正文和引用在切节与离开时确认", async ({ page }) => {
  const account = createAccountDouble();
  await account.attach(page);
  const courses = createCourseAuthoringDouble();
  await courses.attach(page);
  await signIn(page);
  const courseId = courses.courseIds.draft;
  const first = courses.sectionId;
  const second = courses.sectionTwoId;
  await page.goto(`/teacher/courses/${courseId}/sections/${first}`);
  await showSource(page);
  const source = page.getByLabel("Markdown 源码");
  await expect(source).toHaveValue(/欢迎/);
  const dirtyBody = '## 未保存正文\n\n::material{ref="r1"}\n';
  await source.fill(dirtyBody);

  const dialog = page.getByRole("dialog", { name: "存在未保存的修改" });
  await courseTree(page).getByRole("link", { name: "第二节" }).click();
  await expect(dialog).toBeVisible();
  await dialog.getByRole("button", { name: "取消" }).click();
  await expect(dialog).toHaveCount(0);
  await expect(page).toHaveURL(new RegExp(`/sections/${first}$`));
  await expect(source).toHaveValue(dirtyBody);

  await courseTree(page).getByRole("link", { name: "第二节" }).click();
  await expect(dialog).toBeVisible();
  await dialog.getByRole("button", { name: "确认离开" }).click();
  await expect(page).toHaveURL(new RegExp(`/sections/${second}$`));
  await showSource(page);
  await expect(page.getByLabel("Markdown 源码")).toHaveValue("");

  await page.goBack();
  await showSource(page);
  await expect(source).toHaveValue(/欢迎/);
  const displayMode = page.getByLabel("引用 r1 展示方式");
  await displayMode.selectOption("DOWNLOAD");
  await page.getByRole("link", { name: "课程设置" }).click();
  await expect(dialog).toBeVisible();
  await dialog.getByRole("button", { name: "取消" }).click();
  await expect(page).toHaveURL(new RegExp(`/sections/${first}$`));
  await expect(displayMode).toHaveValue("DOWNLOAD");

  await page.getByRole("link", { name: "课程设置" }).click();
  await expect(dialog).toBeVisible();
  await dialog.getByRole("button", { name: "确认离开" }).click();
  await expect(page).toHaveURL(new RegExp(`/teacher/courses/${courseId}$`));

  await page.getByRole("tab", { name: "目录结构" }).click();
  await page.getByRole("link", { name: "小节正文" }).first().click();
  await showSource(page);
  await expect(source).toHaveValue(/欢迎/);
  await source.fill('## 已保存正文\n\n::material{ref="r1"}\n');
  await page.getByRole("button", { name: "保存小节正文" }).click();
  await expect(page.getByText("小节正文已保存。")).toBeVisible();
  await courseTree(page).getByRole("link", { name: "第二节" }).click();
  await expect(page).toHaveURL(new RegExp(`/sections/${second}$`));
  await expect(dialog).toHaveCount(0);
});

test("工具栏所见即所得输入经源码与预览保存", async ({ page }) => {
  const account = createAccountDouble();
  await account.attach(page);
  const courses = createCourseAuthoringDouble();
  await courses.attach(page);
  await signIn(page);
  await page.goto(`/teacher/courses/${courses.courseIds.draft}/sections/${courses.sectionTwoId}`);
  const editor = page.locator(".wysiwyg-editor");
  await expect(page.getByRole("button", { name: "所见即所得" })).toHaveAttribute(
    "aria-pressed",
    "true",
  );
  await expect(editor).toBeVisible();

  await editor.click();
  await page.keyboard.type("学习目标");
  await page.getByRole("button", { name: "标题 2" }).click();
  await expect(editor.locator("h2")).toHaveText("学习目标");
  await expect(editor).toBeFocused();
  await page.keyboard.press("End");
  await page.keyboard.press("Enter");
  await page.getByRole("button", { name: "项目符号列表" }).click();
  await expect(editor).toBeFocused();
  await page.keyboard.type("条目一");
  await page.keyboard.press("Enter");
  await page.keyboard.type("条目二");
  await page.keyboard.press("Enter");
  await page.keyboard.press("Enter");
  await page.getByRole("button", { name: "粗体" }).click();
  await expect(editor).toBeFocused();
  await page.keyboard.type("重点");
  await page.getByRole("button", { name: "粗体" }).click();
  await expect(editor).toBeFocused();
  await page.keyboard.type("说明");
  await page.keyboard.press("Enter");
  await page.keyboard.type("链接文字");
  await editor.getByText("链接文字", { exact: true }).click({ clickCount: 3 });
  await page.getByRole("button", { name: "链接", exact: true }).click();
  await page.getByLabel("链接地址").fill("https://example.com/guide");
  await page.getByRole("button", { name: "应用链接" }).click();
  await expect(editor.locator('a[href="https://example.com/guide"]')).toContainText("链接文字");
  await page.getByRole("button", { name: "链接", exact: true }).click();
  await page.getByLabel("链接地址").fill("javascript:alert(1)");
  await page.getByRole("button", { name: "应用链接" }).click();
  await expect(page.getByRole("alert")).toContainText(
    "链接地址仅支持 http、https、mailto 或站内路径",
  );
  await expect(editor.locator('a[href^="javascript"]')).toHaveCount(0);
  await page.getByRole("button", { name: "取消" }).click();

  await page.getByRole("button", { name: "源码" }).click();
  const source = page.getByLabel("Markdown 源码");
  await expect(source).toHaveValue(/## 学习目标/);
  const markdown = await source.inputValue();
  expect(markdown).toContain("## 学习目标");
  expect(markdown).toContain("- 条目一");
  expect(markdown).toContain("- 条目二");
  expect(markdown).toContain("**重点**");
  expect(markdown).toContain("[链接文字](https://example.com/guide)");
  expect(markdown).not.toContain("javascript:");
  expect(courses.state.drafts.get(courses.courseIds.draft).draftRevision).toBe(3);

  await page.getByRole("button", { name: "预览" }).click();
  const preview = page.locator(".section-editor .markdown-preview");
  await expect(preview).toContainText("学习目标");
  await expect(preview).toContainText("条目一");
  await expect(preview.locator("a")).toHaveAttribute("href", "https://example.com/guide");
  await page.getByRole("button", { name: "保存小节正文" }).click();
  await expect(page.getByText("小节正文已保存。")).toBeVisible();
  expect(courses.state.bodies.get(courses.sectionTwoId).bodyMarkdown).toBe(markdown);
  expect(courses.state.drafts.get(courses.courseIds.draft).draftRevision).toBe(4);
});

test("所见即所得冲突后可明确合并或放弃并同步最新正文", async ({ page }) => {
  const account = createAccountDouble();
  await account.attach(page);
  const courses = createCourseAuthoringDouble();
  await courses.attach(page);
  await signIn(page);
  const courseId = courses.courseIds.draft;
  await page.goto(`/teacher/courses/${courseId}/sections/${courses.sectionId}`);
  const editor = page.locator(".wysiwyg-editor");
  await expect(editor).toBeVisible();

  await editor.getByText("这是第一节正文。").click({ clickCount: 3 });
  await page.keyboard.press("ArrowRight");
  await page.keyboard.type(" 本地修改");
  await expect(editor).toContainText("本地修改");
  courses.bumpRevision();
  await page.getByRole("button", { name: "保存小节正文" }).click();
  await expect(page.getByText(/草稿已被其他编辑更新，保存已暂停/)).toBeVisible();
  await expect(page.getByRole("button", { name: "保存小节正文" })).toBeDisabled();
  await expect(editor).toContainText("本地修改");
  await page.getByRole("button", { name: "保留我的内容并基于最新版本合并" }).click();
  await expect(page.getByText(/已载入最新正文版本/)).toBeVisible();
  await expect(editor).toContainText("本地修改");
  await page.getByRole("button", { name: "保存小节正文" }).click();
  await expect(page.getByText("小节正文已保存。")).toBeVisible();
  expect(courses.state.bodies.get(courses.sectionId).bodyMarkdown).toContain("本地修改");

  await editor.getByText("本地修改", { exact: false }).click({ clickCount: 3 });
  await page.keyboard.press("ArrowRight");
  await page.keyboard.type(" 不应保留");
  await expect(editor).toContainText("不应保留");
  courses.bumpRevision();
  await page.getByRole("button", { name: "保存小节正文" }).click();
  await expect(page.getByText(/草稿已被其他编辑更新，保存已暂停/)).toBeVisible();
  await page.getByRole("button", { name: "放弃本地修改并加载最新正文" }).click();
  await expect(editor).toContainText("本地修改");
  await expect(editor).not.toContainText("不应保留");
  await expect(page.locator('.material-node[data-reference-id="r1"]')).toBeVisible();
  await expect(page.getByRole("button", { name: "保存小节正文" })).toBeEnabled();
});

test("学生直达节编辑链接时不得读取草稿", async ({ page }) => {
  const account = createAccountDouble();
  account.signInAs("student@example.test");
  await account.attach(page);
  const drafts = [];
  page.on("request", (request) => {
    if (request.url().includes("/draft")) drafts.push(request.url());
  });
  await page.goto(
    "/teacher/courses/aaaaaaaa-aaaa-4aaa-8aaa-aaaaaaaaaaa1/sections/cccccccc-cccc-4ccc-8ccc-ccccccccccc2",
  );
  await expect(page).toHaveURL(/\/forbidden$/);
  expect(drafts).toHaveLength(0);
});

test("已下线课程按重新上线送审，不再提交首次上线", async ({ page }) => {
  const account = createAccountDouble();
  await account.attach(page);
  const courses = createCourseAuthoringDouble();
  const draft = courses.state.drafts.get(courses.courseIds.published);
  draft.previouslyPublished = true;
  draft.published = null;
  await courses.attach(page);
  await signIn(page);
  await openCourse(page, "已上线课程");
  await page.getByRole("tab", { name: "审核与发布" }).click();
  await expect(
    page
      .locator(".panel-heading")
      .filter({ has: page.getByRole("button", { name: "返回课程列表" }) }),
  ).toContainText("已下线");
  await expect(page.locator(".detail-row", { hasText: "上线状态" })).toContainText("已下线");
  const sent = page.waitForRequest("**/courses/*/review-requests");
  await page.getByRole("button", { name: "提交重新上线审核" }).click();
  expect((await sent).postDataJSON().type).toBe("REPUBLISH");
  await expect(page.getByText(/待审核申请：重新上线/)).toBeVisible();
  await expect(page.locator(".precheck-list")).toContainText("资料绑定检查通过。");
  await expect(page.locator(".precheck-list")).not.toContainText("BINDING_CHECK");
});

test("已上线课程可提交并撤回下线申请", async ({ page }) => {
  const account = createAccountDouble();
  await account.attach(page);
  const courses = createCourseAuthoringDouble();
  await courses.attach(page);
  await signIn(page);
  await openCourse(page, "已上线课程");

  await page.getByRole("tab", { name: "审核与发布" }).click();
  await expect(page.locator(".detail-row", { hasText: "上线状态" })).toContainText("已上线");
  const publishedTime = page.locator(".detail-row", { hasText: "上线时间" });
  await expect(publishedTime.locator("time")).toHaveAttribute("datetime", "2026-12-10T02:00:00Z");
  const localizedTime = await publishedTime.locator("time").innerText();
  expect(localizedTime).not.toBe("2026-12-10T02:00:00Z");
  expect(localizedTime).not.toMatch(/T\d{2}:\d{2}/u);
  expect(localizedTime).toMatch(/2026/u);
  const reviewBodyText = await page.locator("body").innerText();
  expect(reviewBodyText).not.toContain("99999999-9999-4999-8999-999999999991");
  expect(reviewBodyText).not.toContain("内容版本");
  await page.getByLabel("下线原因").fill("内容过时");
  await page.getByRole("button", { name: "提交下线申请" }).click();
  await expect(page.getByText("下线申请已提交。")).toBeVisible();
  await expect(page.getByText(/待审核下线申请/)).toBeVisible();
  await page.getByRole("button", { name: "撤回下线申请" }).click();
  await expect(page.getByText(/申请已撤回/)).toBeVisible();
});

for (const [code, reason] of [
  ["INDEX_EXECUTION_FAILED", "课程搜索索引构建失败。"],
  ["UNKNOWN_INDEX_FAILURE", "暂时无法确定具体原因。"],
]) {
  test(`教师端发布失败显示中文原因且没有重试入口：${code ?? "无失败码"}`, async ({ page }) => {
    const account = createAccountDouble();
    await account.attach(page);
    const courses = createCourseAuthoringDouble();
    courses.setPublicationFailed(code);
    await courses.attach(page);
    await signIn(page);
    await openCourse(page, "已上线课程");
    await page.getByRole("tab", { name: "审核与发布" }).click();
    await expect(page.getByRole("alert")).toHaveText(`课程发布失败。${reason}请联系管理员处理。`);
    await expect(page.locator("body")).not.toContainText(code ?? "null");
    await expect(page.getByRole("button", { name: "重试发布" })).toHaveCount(0);
  });
}

for (const [code, reason] of [["BINDING_MATERIAL_NOT_AVAILABLE", "绑定的资料当前不可用。"]]) {
  test(`教师端发布候选失效显示原因且不能重试：${code}`, async ({ page }) => {
    const account = createAccountDouble();
    await account.attach(page);
    const courses = createCourseAuthoringDouble();
    courses.setPublicationInvalidated(code);
    await courses.attach(page);
    await signIn(page);
    await openCourse(page, "已上线课程");
    await page.getByRole("tab", { name: "审核与发布" }).click();
    await expect(page.getByRole("alert")).toHaveText(
      `发布候选已失效，请修改草稿后重新送审。${reason}`,
    );
    await expect(page.locator("body")).not.toContainText(code);
    await expect(page.getByRole("button", { name: "重试发布" })).toHaveCount(0);
  });
}

test("课程信息和简介未保存修改在切换与保存成功前受保护", async ({ page }) => {
  const account = createAccountDouble();
  await account.attach(page);
  const courses = createCourseAuthoringDouble();
  await courses.attach(page);
  await signIn(page);
  const courseId = courses.courseIds.draft;
  await page.goto(`/teacher/courses/${courseId}`);
  const name = page.getByLabel("课程名称", { exact: true });
  const intro = page.getByLabel("课程简介");
  await expect(name).toHaveValue("示例课程");

  await name.fill("未保存课程名");
  await intro.fill("未保存简介");
  await expect.poll(() => beforeUnloadBlocked(page)).toBe(true);
  const dialog = page.getByRole("dialog", { name: "存在未保存的修改" });
  await page.getByRole("tab", { name: "目录结构" }).click();
  await expect(dialog).toBeVisible();
  await dialog.getByRole("button", { name: "取消" }).click();
  await expect(dialog).toHaveCount(0);
  await expect(page).toHaveURL(new RegExp(`/teacher/courses/${courseId}$`));
  await expect(name).toHaveValue("未保存课程名");
  await expect(intro).toHaveValue("未保存简介");

  courses.bumpRevision();
  await page.getByRole("button", { name: "保存课程信息" }).click();
  await expect(page.getByText(/草稿已被其他编辑更新/)).toBeVisible();
  await expect(name).toHaveValue("未保存课程名");
  await page.getByRole("tab", { name: "目录结构" }).click();
  await expect(dialog).toBeVisible();
  await dialog.getByRole("button", { name: "取消" }).click();

  await page.getByRole("button", { name: "保存课程信息" }).click();
  await expect(page.getByText("课程信息已保存。")).toBeVisible();
  await expect(page.getByText(/草稿版本 5/)).toBeVisible();
  await expect.poll(() => beforeUnloadBlocked(page)).toBe(false);
  await page.getByRole("tab", { name: "目录结构" }).click();
  await expect(dialog).toHaveCount(0);
  await expect(page).toHaveURL(/\?tab=structure$/);
});

test("目录含跨章移动的未保存修改在取消时保留并在保存后清除", async ({ page }) => {
  const account = createAccountDouble();
  await account.attach(page);
  const courses = createCourseAuthoringDouble();
  const courseId = courses.courseIds.draft;
  courses.state.drafts.get(courseId).chapters.push({
    chapterId: "bbbbbbbb-bbbb-4bbb-8bbb-bbbbbbbbbbb2",
    seq: 2,
    title: "第二章",
    sections: [],
  });
  await courses.attach(page);
  await signIn(page);
  await page.goto(`/teacher/courses/${courseId}?tab=structure`);
  const row = page
    .locator(".structure-sections .structure-row")
    .filter({ has: page.getByLabel("小节 1.1") });
  await row.getByRole("button", { name: "移入下一章" }).click();
  const movedSection = page.locator(".structure-chapter").nth(1).getByLabel("小节 2.1");
  await expect(movedSection).toHaveValue("第一节");
  await expect.poll(() => beforeUnloadBlocked(page)).toBe(true);

  const dialog = page.getByRole("dialog", { name: "存在未保存的修改" });
  await page.getByRole("tab", { name: "课程信息" }).click();
  await expect(dialog).toBeVisible();
  await dialog.getByRole("button", { name: "取消" }).click();
  await expect(page).toHaveURL(/\?tab=structure$/);
  await expect(movedSection).toHaveValue("第一节");

  await page.getByRole("button", { name: "保存目录结构" }).click();
  await expect(page.getByText("目录结构已保存。")).toBeVisible();
  await expect.poll(() => beforeUnloadBlocked(page)).toBe(false);
  const saved = courses.state.drafts.get(courseId).chapters;
  expect(saved[1].sections.map((section) => section.sectionId)).toContain(courses.sectionId);
  await page.getByRole("tab", { name: "课程信息" }).click();
  await expect(dialog).toHaveCount(0);
  await expect(page).toHaveURL(/\?tab=metadata$/);
});

test("分类与标签未保存修改在取消时保留并在保存后清除", async ({ page }) => {
  const account = createAccountDouble();
  await account.attach(page);
  const courses = createCourseAuthoringDouble();
  await courses.attach(page);
  await signIn(page);
  const courseId = courses.courseIds.draft;
  await page.goto(`/teacher/courses/${courseId}?tab=taxonomy`);
  await expect(page.getByLabel("课程分类")).toBeVisible();
  await page.getByLabel("课程分类").selectOption({ label: "计算机基础" });
  await page.getByLabel("分类「计算机基础」改名提案").fill("计算机科学");
  await page.getByRole("checkbox", { name: /算法/ }).check();
  await page.getByLabel("新建标签提案").fill("新主题");
  await page.getByRole("button", { name: "添加新标签" }).click();
  await expect.poll(() => beforeUnloadBlocked(page)).toBe(true);

  const dialog = page.getByRole("dialog", { name: "存在未保存的修改" });
  await page.getByRole("tab", { name: "课程信息" }).click();
  await expect(dialog).toBeVisible();
  await dialog.getByRole("button", { name: "取消" }).click();
  await expect(page).toHaveURL(/\?tab=taxonomy$/);
  await expect(page.getByLabel("课程分类")).toHaveValue(/[0-9a-f-]+$/u);
  await expect(page.getByLabel("分类「计算机基础」改名提案")).toHaveValue("计算机科学");
  await expect(page.getByRole("checkbox", { name: /算法/ })).toBeChecked();
  await expect(page.locator(".reference-list")).toContainText("新标签：新主题");

  await page.getByRole("button", { name: "保存分类与标签" }).click();
  await expect(page.getByText("分类与标签已保存。")).toBeVisible();
  await expect.poll(() => beforeUnloadBlocked(page)).toBe(false);
  await expect(page.getByText("新标签：新主题")).toHaveCount(0);
  await page.getByRole("tab", { name: "课程信息" }).click();
  await expect(dialog).toHaveCount(0);
  await expect(page).toHaveURL(/\?tab=metadata$/);
  const savedTaxonomy = courses.state.drafts.get(courseId).taxonomy;
  expect(savedTaxonomy.categoryId).toBeTruthy();
  expect(savedTaxonomy.tagIds.length).toBeGreaterThanOrEqual(1);
});

test("小节行进入对应正文，窄屏可切换小节，支持拖入和替换资料", async ({ page }) => {
  const account = createAccountDouble();
  await account.attach(page);
  const courses = createCourseAuthoringDouble();
  await courses.attach(page);
  await signIn(page);
  await openCourse(page, "示例课程");
  await page.getByRole("tab", { name: "目录结构" }).click();
  const rows = page.locator(".structure-sections li");
  await expect(rows).toHaveCount(2);
  await rows.nth(1).getByRole("link", { name: "小节正文" }).click();
  const second = courses.state.drafts.get(courses.courseIds.draft).chapters[0].sections[1];
  await expect(page).toHaveURL(new RegExp(`/sections/${second.sectionId}$`));
  const toolbar = page.getByRole("toolbar", { name: "正文格式工具栏" });
  await expect(toolbar.locator("button > svg")).toHaveCount(17);
  await expect(toolbar.getByRole("button", { name: "粗体" })).toHaveAttribute("title", "粗体");
  const toggle = page.getByRole("button", { name: "切换小节" });
  await expect(toggle).toBeHidden();
  await page.setViewportSize({ width: 390, height: 844 });
  await toggle.click();
  const drawer = page.getByRole("dialog", { name: "章节目录" });
  await drawer.getByRole("link", { name: "第一节" }).click();
  await expect(drawer).toBeHidden();
  await expect(page).toHaveURL(new RegExp(`/sections/${courses.sectionId}$`));
  await page.getByRole("button", { name: "插入资料" }).click();
  const picker = page.getByRole("dialog");
  await expect(picker.locator(".picker-row").first()).toBeVisible();
  expect(await picker.evaluate((el) => el.scrollWidth <= el.clientWidth)).toBe(true);
  await picker.getByRole("tab", { name: "新建资料并上传" }).click();
  async function drop(names) {
    const transfer = await page.evaluateHandle((values) => {
      const dt = new DataTransfer();
      for (const name of values)
        dt.items.add(new File(["sample"], name, { type: "application/pdf" }));
      return dt;
    }, names);
    await picker.locator(".material-dropzone").dispatchEvent("drop", { dataTransfer: transfer });
    await transfer.dispose();
  }
  await drop(["甲.pdf", "乙.pdf"]);
  await expect(picker.getByRole("alert")).toContainText("一个文件");
  await drop(["讲义.pdf"]);
  await expect(picker.getByLabel("资料名称")).toHaveValue("讲义");
  await picker.getByLabel("资料名称").fill("手动标题");
  await drop(["补充.pdf"]);
  await expect(picker).toContainText("补充.pdf");
  await expect(picker.getByLabel("资料名称")).toHaveValue("手动标题");
  await picker.getByRole("button", { name: "移除文件" }).click();
  await expect(picker).toContainText("选择文件");
});
