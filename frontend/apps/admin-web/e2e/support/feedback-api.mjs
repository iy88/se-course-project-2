// Feedback handling endpoints (FB-03, FB-05, FB-06 and FB-07) for the admin-web double.

import { failure, isFailure, now, ok, paginate, requireAdmin } from "./http.mjs";

export const FEEDBACK_IDS = {
  assigned: "dddddddd-dddd-4ddd-8ddd-000000000001",
  transferred: "dddddddd-dddd-4ddd-8ddd-000000000002",
  conclusion: "dddddddd-dddd-4ddd-8ddd-000000000003",
};

const TARGET_VERSION_ID = "eeeeeeee-eeee-4eee-8eee-000000000001";

/** The three scenarios the specs open by target label. */
function sampleFeedback(handler) {
  return [
    {
      feedbackId: FEEDBACK_IDS.assigned,
      targetLabel: "示例课程 A",
      targetType: "course",
      type: "course_metadata",
      stage: "pending",
      revision: 1,
      submittedAt: "2026-12-01T02:00:00Z",
      updatedAt: "2026-12-01T02:00:00Z",
      description: "课程简介与实际情况不一致",
      targetVersion: TARGET_VERSION_ID,
      transferReason: null,
      pendingTransferRequest: null,
      assignee: null,
      conclusion: null,
      disputes: [],
    },
    {
      feedbackId: FEEDBACK_IDS.transferred,
      targetLabel: "示例课程 A · 第 2 章 · 第 1 节",
      targetType: "section",
      type: "section_content",
      stage: "in_progress",
      revision: 3,
      submittedAt: "2026-11-28T02:00:00Z",
      updatedAt: "2026-12-04T02:00:00Z",
      description: "正文引用与资料不一致",
      targetVersion: TARGET_VERSION_ID,
      transferReason: "需要课程负责人复核",
      pendingTransferRequest: {
        requestId: "ffffffff-ffff-4fff-8fff-000000000001",
        requestedBy: handler,
        requestedAt: "2026-12-03T02:00:00Z",
        reason: "需要课程负责人复核",
      },
      assignee: handler,
      conclusion: null,
      disputes: [{ reason: "证据与正文不一致", disputedAt: "2026-12-04T02:00:00Z" }],
    },
    {
      feedbackId: FEEDBACK_IDS.conclusion,
      targetLabel: "示例资料：讲义.pdf",
      targetType: "material",
      type: "material_content",
      stage: "in_progress",
      revision: 2,
      submittedAt: "2026-11-29T02:00:00Z",
      updatedAt: "2026-12-02T02:00:00Z",
      description: "资料页码与正文引用不一致",
      targetVersion: TARGET_VERSION_ID,
      transferReason: null,
      pendingTransferRequest: null,
      assignee: null,
      conclusion: null,
      disputes: [],
    },
  ];
}

function generatedFeedback() {
  const rows = [];
  for (let index = 4; index <= 23; index += 1) {
    rows.push({
      feedbackId: `dddddddd-dddd-4ddd-8ddd-${String(index).padStart(12, "0")}`,
      targetLabel: `示例课程 B · 第 ${index} 项`,
      targetType: index % 2 === 0 ? "chapter" : "section",
      type: index % 2 === 0 ? "chapter_metadata" : "section_content",
      stage: "pending",
      revision: 1,
      submittedAt: "2026-11-20T02:00:00Z",
      updatedAt: "2026-11-20T02:00:00Z",
      description: "目录顺序与正文不一致",
      targetVersion: TARGET_VERSION_ID,
      transferReason: null,
      pendingTransferRequest: null,
      assignee: null,
      conclusion: null,
      disputes: [],
    });
  }
  return rows;
}

export function seedFeedback(accounts) {
  const teacher = accounts.find((account) => account.role === "TEACHER");
  const handler = {
    id: teacher.accountId,
    name: teacher.displayName,
    role: teacher.role,
  };
  return [...sampleFeedback(handler), ...generatedFeedback()];
}

export function byId(entries, feedbackId) {
  return entries.find((entry) => entry.feedbackId === feedbackId);
}

function inboxView(entry) {
  return {
    feedbackId: entry.feedbackId,
    type: entry.type,
    stage: entry.stage,
    targetLabel: entry.targetLabel,
    hasAssignee: Boolean(entry.assignee),
    transferReason: entry.transferReason,
    pendingTransferRequest: entry.pendingTransferRequest,
    revision: entry.revision,
    submittedAt: entry.submittedAt,
    updatedAt: entry.updatedAt,
  };
}

export function inbox(state, request) {
  const admin = requireAdmin(state);
  if (isFailure(admin)) return admin;
  const query = request.query ?? {};
  let rows = state.feedback.filter(
    (entry) => entry.stage === "pending" || entry.stage === "in_progress",
  );
  if (query.stage) rows = rows.filter((entry) => entry.stage === query.stage);
  const sorted = [...rows].sort(
    (left, right) =>
      right.updatedAt.localeCompare(left.updatedAt) ||
      left.feedbackId.localeCompare(right.feedbackId),
  );
  const page = paginate(sorted, query);
  return ok(200, { ...page, items: page.items.map(inboxView) });
}

function detailView(entry) {
  return {
    feedbackId: entry.feedbackId,
    type: entry.type,
    stage: entry.stage,
    revision: entry.revision,
    targetType: entry.targetType,
    assignee: entry.assignee,
    transferReason: entry.transferReason,
    conclusion: entry.conclusion,
    evidenceSummary: { count: 2, versionId: TARGET_VERSION_ID },
    targetVersion: entry.targetVersion,
    description: entry.description,
    disputes: entry.disputes,
    canDispute: false,
    evidence: [],
  };
}

export function detail(state, request, params) {
  const admin = requireAdmin(state);
  if (isFailure(admin)) return admin;
  const entry = byId(state.feedback, params[0]);
  return entry
    ? ok(200, detailView(entry))
    : failure(404, "FEEDBACK_NOT_FOUND", "反馈不存在或不可查看。");
}

export function assignmentCandidates(state, request, params) {
  const admin = requireAdmin(state);
  if (isFailure(admin)) return admin;
  if (!byId(state.feedback, params[0])) return failure(404, "FEEDBACK_NOT_FOUND", "反馈不存在。");
  const teacher = state.accounts.find((entry) => entry.email === "teacher@example.test");
  return ok(
    200,
    teacher?.accountStatus === "ENABLED"
      ? [{ accountId: teacher.accountId, displayName: teacher.displayName, email: teacher.email }]
      : [],
  );
}

function staleRevision(entry) {
  return failure(409, "REVISION_CONFLICT", "内容已更新，请刷新后重试。", {
    details: { revision: entry.revision },
  });
}

export function assignment(state, request, params) {
  const admin = requireAdmin(state);
  if (isFailure(admin)) return admin;
  const entry = byId(state.feedback, params[0]);
  if (!entry) return failure(404, "FEEDBACK_NOT_FOUND", "反馈不存在或不可查看。");
  const body = request.body ?? {};
  if (body.expectedRevision !== entry.revision) return staleRevision(entry);
  const reason = String(body.reason ?? "").trim();
  if (!reason) return failure(422, "INPUT_INVALID", "请填写分派原因。");
  if (body.action === "request_transfer") {
    entry.pendingTransferRequest = {
      requestId: "ffffffff-ffff-4fff-8fff-000000000002",
      requestedBy: { id: admin.accountId, name: admin.displayName, role: admin.role },
      requestedAt: now(),
      reason,
    };
    entry.transferReason = reason;
  } else if (body.action === "reassign") {
    if (!body.assigneeId) return failure(422, "INPUT_INVALID", "请指定处理人。");
    entry.assignee = { id: body.assigneeId, name: "示例处理人", role: "TEACHER" };
    entry.pendingTransferRequest = null;
    entry.transferReason = reason;
  } else {
    entry.assignee = { id: admin.accountId, name: admin.displayName, role: admin.role };
    entry.pendingTransferRequest = null;
    entry.transferReason = reason;
  }
  entry.revision += 1;
  entry.updatedAt = now();
  return ok(200, {
    stage: entry.stage,
    assignee: entry.assignee,
    revision: entry.revision,
    transferReason: entry.transferReason,
    pendingTransferRequest: entry.pendingTransferRequest,
  });
}

export function conclusions(state, request, params) {
  const admin = requireAdmin(state);
  if (isFailure(admin)) return admin;
  const entry = byId(state.feedback, params[0]);
  if (!entry) return failure(404, "FEEDBACK_NOT_FOUND", "反馈不存在或不可查看。");
  if (entry.assignee?.id !== admin.accountId) {
    return failure(403, "FORBIDDEN", "当前账号不是该反馈的处理人。");
  }
  if (entry.stage !== "in_progress") {
    return failure(409, "FEEDBACK_STAGE_CONFLICT", "反馈不在处理中阶段。");
  }
  const body = request.body ?? {};
  if (body.expectedRevision !== entry.revision) return staleRevision(entry);
  const result = String(body.result ?? "").trim();
  const basis = String(body.basis ?? "").trim();
  if (!result) return failure(422, "INPUT_INVALID", "请填写结论结果。");
  if (!basis) return failure(422, "INPUT_INVALID", "请填写结论依据。");
  entry.conclusion = {
    result,
    basis,
    needRevision: Boolean(body.needRevision),
    recordedAt: now(),
  };
  entry.stage = "replied";
  entry.revision += 1;
  entry.updatedAt = now();
  return ok(200, { stage: "replied", conclusion: entry.conclusion, handler: entry.assignee });
}

export function acceptance(state, request, params) {
  const admin = requireAdmin(state);
  if (isFailure(admin)) return admin;
  const entry = byId(state.feedback, params[0]);
  if (!entry) return failure(404, "FEEDBACK_NOT_FOUND", "反馈不存在或不可查看。");
  if (!entry.assignee || entry.assignee.id !== admin.accountId) {
    return failure(403, "FORBIDDEN", "当前账号不是该反馈的处理人。");
  }
  const expectedRevision = request.query?.expectedRevision;
  if (expectedRevision !== undefined && Number(expectedRevision) !== entry.revision) {
    return staleRevision(entry);
  }
  if (entry.stage !== "pending") {
    return failure(409, "FEEDBACK_STAGE_CONFLICT", "当前反馈阶段不能受理。");
  }
  entry.stage = "in_progress";
  entry.revision += 1;
  entry.updatedAt = now();
  return ok(200, {
    stage: entry.stage,
    assignee: entry.assignee,
    revision: entry.revision,
    acceptedAt: now(),
  });
}
