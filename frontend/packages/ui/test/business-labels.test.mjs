import assert from "node:assert/strict";
import { test } from "node:test";
import { feedbackAuditOutcome, feedbackTransferReason } from "../src/feedback-labels.ts";
import { maintenanceEventActionLabel, maintenanceEventReason } from "../src/maintenance-labels.ts";

test("反馈的系统分派原因、人工说明和空值分别处理", () => {
  assert.equal(
    feedbackTransferReason("no_eligible_maintainer", false),
    "暂无合格维护人，已转交管理员处理",
  );
  assert.equal(feedbackTransferReason("ADMIN_QUEUE", false), "等待管理员处理");
  assert.equal(
    feedbackTransferReason("DISPUTE_ESCALATED", false),
    "提交人提出异议，已转交管理员复核",
  );
  assert.equal(feedbackTransferReason("PENDING_NEW_ROUTE", false), "等待分派");
  for (const note of ["ADMIN_QUEUE", "PDF_RENDER", "请教研组核对 ADMIN_QUEUE 的说明。"]) {
    assert.equal(feedbackTransferReason(note, true), note);
  }
  assert.equal(feedbackTransferReason(null, false), "无");
});

test("资料审核结果不回显未知枚举", () => {
  assert.equal(feedbackAuditOutcome("APPROVED"), "已通过");
  assert.equal(feedbackAuditOutcome("REJECTED"), "已驳回");
  assert.equal(feedbackAuditOutcome("NEW_OUTCOME"), "审核结果待确认");
});

test("自动关闭可由人员操作触发，普通退回则保留原始说明", () => {
  assert.equal(maintenanceEventActionLabel("NEW_ACTION"), "事项更新");
  assert.equal(
    maintenanceEventReason({
      actorType: "USER",
      action: "TRANSFER_AUTO_CLOSED",
      reason: "ITEM_CLOSED",
    }),
    "事项已办结",
  );
  assert.equal(
    maintenanceEventReason({ actorType: "USER", action: "RETURNED_TO_POOL", reason: "PDF_RENDER" }),
    "PDF_RENDER",
  );
  assert.equal(
    maintenanceEventReason({ actorType: "SYSTEM", action: "FUTURE", reason: "UNKNOWN_REASON" }),
    null,
  );
});
