import { strict as assert } from "node:assert";
import { readFileSync } from "node:fs";

const progress = JSON.parse(readFileSync("backend/.project2/field-course.json"));
if (!progress.guest || process.argv.includes("--fresh")) throw Error("请先完成演示数据生成");
const { login, invitations } = await import("./client.mjs");

invitations();
const t = await login("field0");
const admin = await login("review");
const student = await login("field5");
function saved(key) {
  if (!Object.hasOwn(progress.steps, key)) throw Error("演示步骤尚未完成：" + key);
  return progress.steps[key];
}
const path = "/courses/" + (await saved("课程0"));
const { courseId, contentId, chapters } = await student(path);
assert.equal(chapters.length, 2);
const query = "/courses?keyword=" + encodeURIComponent("热岛");
const response = await fetch("http://127.0.0.1:8080/api/v1/public" + query, { redirect: "error" });
assert.equal(response.status, 200, "公开课程搜索失败");
for (const result of [await response.json(), await student(query)]) {
  assert.ok(result.items.some((item) => item.courseId === courseId), "搜索未命中主课");
}
console.log("访客和学生搜索均命中主课");
const modes = new Set();
const files = new Map();
for (const { sectionId } of chapters.flatMap((c) => c.sections)) {
  const body = await student(path + "/sections/" + sectionId + "?contentId=" + contentId);
  for (const ref of body.references) {
    assert.ok(body.bodyMarkdown.includes(ref.referenceId));
    modes.add(ref.displayMode);
    files.set(ref.logicalFileId, { sectionId, referenceId: ref.referenceId });
  }
}
assert.deepEqual(modes, new Set(["IMAGE", "PDF", "DOWNLOAD"]));
assert.equal(files.size, 6);
const types = new Set();
for (const name of [
  "guide.pdf",
  "sites.jpg",
  "field.docx",
  "observations.xlsx",
  "curve.png",
  "seminar.pptx",
]) {
  const { materialId } = await saved("上传" + name);
  assert.ok(files.has(materialId));
  const m = await admin("/materials/" + materialId + "/management");
  const version = m.versions.find((v) => v.versionId === m.currentAvailableVersionId);
  assert.equal(version.status, "AVAILABLE");
  types.add(version.file.mediaType);
  if (process.argv.includes("--files")) {
    const { sectionId, referenceId } = files.get(materialId);
    const url = await student(
      path +
        "/sections/" +
        sectionId +
        "/references/" +
        referenceId +
        "/open?contentId=" +
        contentId +
        "&visitId=" +
        crypto.randomUUID(),
    );
    assert.ok(url.hostname.endsWith(".aliyuncs.com"));
    const response = await fetch(url, { redirect: "error" }).catch(() => null);
    assert.ok(response?.ok, "无法读取 " + name);
    const expected = name === "field.docx" ? "corrected.docx" : name;
    const bytes = Buffer.from(await response.arrayBuffer());
    assert.ok(
      bytes.equals(readFileSync(new URL("./assets/" + expected, import.meta.url))),
      "文件内容不符 " + name,
    );
    console.log("已核对原件", expected);
  }
}
assert.equal(types.size, 6);
assert.equal((await t(path + "/draft")).published.publishedContentId, contentId);
console.log("主课发布版本、六种文件与三种展示方式核对通过", courseId);
for (const who of [
  "dean",
  "review",
  "field0",
  "field1",
  "field2",
  "guest",
  "field5",
  "field6",
  "field7",
]) {
  const user = await login(who);
  const { unreadCount } = await user("/notifications/unread-count");
  console.log(who, "未读", unreadCount);
}
