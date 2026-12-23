import assert from "node:assert/strict";
import { test } from "node:test";
import { formatQaLocatorText, formatQaLocatorUnitRef } from "../src/index.ts";

test("formats page locators into readable Chinese labels without losing raw unitRef handling", () => {
  assert.equal(formatQaLocatorUnitRef("PAGE/p=3"), "第 3 页");
  assert.equal(formatQaLocatorUnitRef("p=12"), "第 12 页");
  assert.equal(formatQaLocatorUnitRef("paragraph=4"), "第 4 段");
  assert.equal(formatQaLocatorUnitRef("slide=2"), "第 2 张幻灯片");
  assert.equal(formatQaLocatorUnitRef("sheet=1&cell=B2"), "工作表 1 · 单元格 B2");
  assert.equal(formatQaLocatorUnitRef("sheet=0"), "工作表 0");
  assert.equal(formatQaLocatorUnitRef("file=chapter.pdf"), "全文");
  assert.equal(formatQaLocatorUnitRef("custom=ref"), "custom=ref");
});

test("formats citation locator summary ranges and multiple locations", () => {
  assert.equal(formatQaLocatorText([]), "未记录定位信息");
  assert.equal(formatQaLocatorText(undefined), "未记录定位信息");
  assert.equal(formatQaLocatorText([{ unitRef: "PAGE/p=3" }]), "第 3 页");
  assert.equal(
    formatQaLocatorText([{ unitRef: "p=3", start: 10, end: 20 }, { unitRef: "p=4" }]),
    "第 3 页（第 10–20 字） 等 2 处",
  );
});
