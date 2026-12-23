// Course maintenance item endpoints (C-16, C-17 and C-18) for the admin-web double.

import { failure, isFailure, now, ok, paginate, requireAdmin } from "./http.mjs";

export const MAINTENANCE_IDS = {
  fallback: "aaaaaaaa-1111-4111-8111-000000000001",
  shared: "aaaaaaaa-1111-4111-8111-000000000002",
  transfer: "aaaaaaaa-1111-4111-8111-000000000003",
  closed: "aaaaaaaa-1111-4111-8111-000000000004",
};

export const MAINTENANCE_TRANSFER_IDS = {
  newer: "bbbbbbbb-1111-4111-8111-000000000002",
};

export function seedMaintenance(accounts, admin) {
  const teacher = accounts.find((account) => account.role === "TEACHER");
  const teacherSummary = { accountId: teacher.accountId, displayName: teacher.displayName };
  const adminSummary = { accountId: admin.accountId, displayName: admin.displayName };
  return {
    items: maintenanceItems(teacherSummary, adminSummary),
    events: maintenanceEvents(teacherSummary, adminSummary),
  };
}

function maintenanceItems(teacherSummary, adminSummary) {
  return [
    {
      itemId: MAINTENANCE_IDS.fallback,
      courseId: "cccccccc-1111-4111-8111-000000000001",
      courseName: "示例课程 A",
      sourceReviewRequestId: "dddddddd-1111-4111-8111-000000000001",
      requirement: "补充课程简介中的先修说明",
      disposition: "ADMIN_PENDING",
      status: "OPEN",
      assignee: null,
      revision: 3,
      progress: null,
      conclusion: null,
      pendingTransfer: null,
      allowedActions: ["ASSIGN_FALLBACK"],
      createdAt: "2026-12-03T02:00:00Z",
      updatedAt: "2026-12-03T02:00:00Z",
      closedAt: null,
    },
    {
      itemId: MAINTENANCE_IDS.shared,
      courseId: "cccccccc-1111-4111-8111-000000000002",
      courseName: "示例课程 B",
      sourceReviewRequestId: "dddddddd-1111-4111-8111-000000000002",
      requirement: "调整第 2 章目录结构",
      disposition: "SHARED_POOL",
      status: "OPEN",
      assignee: null,
      revision: 2,
      progress: null,
      conclusion: null,
      pendingTransfer: null,
      allowedActions: ["CLAIM"],
      createdAt: "2026-12-02T02:00:00Z",
      updatedAt: "2026-12-02T02:00:00Z",
      closedAt: null,
    },
    {
      itemId: MAINTENANCE_IDS.transfer,
      courseId: "cccccccc-1111-4111-8111-000000000003",
      courseName: "示例课程 C",
      sourceReviewRequestId: "dddddddd-1111-4111-8111-000000000003",
      requirement: "更新节正文中的资料引用",
      disposition: "ASSIGNED",
      status: "OPEN",
      assignee: teacherSummary,
      revision: 4,
      progress: "正在核对引用位置",
      conclusion: null,
      pendingTransfer: {
        transferId: MAINTENANCE_TRANSFER_IDS.newer,
        targetAccountId: adminSummary.accountId,
        targetDisplayName: adminSummary.displayName,
        requestedAt: "2026-12-04T02:00:00Z",
      },
      allowedActions: ["ACCEPT_TRANSFER", "REJECT_TRANSFER"],
      createdAt: "2026-12-01T02:00:00Z",
      updatedAt: "2026-12-04T02:00:00Z",
      closedAt: null,
    },
    {
      itemId: MAINTENANCE_IDS.closed,
      courseId: "cccccccc-1111-4111-8111-000000000004",
      courseName: "示例课程 D",
      sourceReviewRequestId: "dddddddd-1111-4111-8111-000000000004",
      requirement: "修正课程目标描述",
      disposition: null,
      status: "CLOSED",
      assignee: null,
      revision: 5,
      progress: "已修改课程简介",
      conclusion: "已补充课程目标说明",
      pendingTransfer: null,
      allowedActions: [],
      createdAt: "2026-11-28T02:00:00Z",
      updatedAt: "2026-12-03T02:00:00Z",
      closedAt: "2026-12-03T02:00:00Z",
    },
  ];
}

function maintenanceEvents(teacherSummary, adminSummary) {
  return {
    [MAINTENANCE_IDS.fallback]: [
      {
        seq: 1,
        occurredAt: "2026-12-03T02:00:00Z",
        actorType: "SYSTEM",
        action: "CREATED",
        reason: "补充课程简介中的先修说明",
      },
    ],
    [MAINTENANCE_IDS.shared]: [
      {
        seq: 1,
        occurredAt: "2026-12-02T02:00:00Z",
        actorType: "SYSTEM",
        action: "CREATED",
        reason: "调整第 2 章目录结构",
      },
    ],
    [MAINTENANCE_IDS.transfer]: [
      {
        seq: 1,
        occurredAt: "2026-12-01T02:00:00Z",
        actorType: "SYSTEM",
        action: "CREATED",
        reason: "更新节正文中的资料引用",
      },
      {
        seq: 2,
        occurredAt: "2026-12-04T02:00:00Z",
        actorType: "USER",
        actor: teacherSummary,
        action: "TRANSFER_REQUESTED",
        transferId: MAINTENANCE_TRANSFER_IDS.newer,
        targetUser: adminSummary,
      },
    ],
    [MAINTENANCE_IDS.closed]: [
      {
        seq: 1,
        occurredAt: "2026-11-28T02:00:00Z",
        actorType: "SYSTEM",
        action: "CREATED",
        reason: "修正课程目标描述",
      },
      {
        seq: 2,
        occurredAt: "2026-12-01T02:00:00Z",
        actorType: "USER",
        actor: teacherSummary,
        action: "PROGRESS_UPDATED",
        progress: "已修改课程简介",
      },
      {
        seq: 3,
        occurredAt: "2026-12-03T02:00:00Z",
        actorType: "USER",
        actor: teacherSummary,
        action: "COMPLETED",
        conclusion: "已补充课程目标说明",
      },
    ],
  };
}

function pushEvent(state, itemId, event) {
  const list = state.maintenanceEvents[itemId] ?? [];
  const nextSeq = list.reduce((max, entry) => Math.max(max, entry.seq), 0) + 1;
  list.push({ seq: nextSeq, occurredAt: now(), actorType: "USER", ...event });
  state.maintenanceEvents[itemId] = list;
}

export function maintenanceListView(item) {
  return { ...item, transferCandidates: [] };
}

function findItem(state, itemId) {
  return state.maintenance.find((entry) => entry.itemId === itemId);
}

export function listMaintenance(state, request) {
  const admin = requireAdmin(state);
  if (isFailure(admin)) return admin;
  const query = request.query ?? {};
  state.maintenanceListRequests.push(query);
  const status = query.status ?? "OPEN";
  let rows = state.maintenance.filter((entry) => entry.status === status);
  if (query.disposition) rows = rows.filter((entry) => entry.disposition === query.disposition);
  const page = paginate(rows, query);
  return ok(200, { ...page, items: page.items.map(maintenanceListView) });
}

export function maintenanceDetail(state, request, params) {
  const admin = requireAdmin(state);
  if (isFailure(admin)) return admin;
  const item = findItem(state, params[0]);
  return item
    ? ok(200, maintenanceListView(item))
    : failure(404, "MAINTENANCE_ITEM_NOT_FOUND", "维护事项不存在。");
}

export function maintenanceHistory(state, request, params) {
  const admin = requireAdmin(state);
  if (isFailure(admin)) return admin;
  const item = findItem(state, params[0]);
  if (!item) return failure(404, "MAINTENANCE_ITEM_NOT_FOUND", "维护事项不存在。");
  const events = state.maintenanceEvents[item.itemId] ?? [];
  const page = paginate(events, request.query ?? {});
  return ok(200, page);
}

export function maintainerAction(state, request, params) {
  const admin = requireAdmin(state);
  if (isFailure(admin)) return admin;
  const item = findItem(state, params[0]);
  if (!item) return failure(404, "MAINTENANCE_ITEM_NOT_FOUND", "维护事项不存在。");
  const body = request.body ?? {};
  const idempotencyKey =
    request.headers?.["idempotency-key"] ?? request.headers?.["Idempotency-Key"];
  if (typeof idempotencyKey !== "string" || idempotencyKey.trim() === "") {
    return failure(400, "INVALID_REQUEST", "缺少 Idempotency-Key。");
  }
  state.maintenanceActionCalls.push({ itemId: item.itemId, body, idempotencyKey });
  if (item.status !== "OPEN") return failure(409, "ITEM_CLOSED", "事项已办结。");
  if (body.expectedRevision !== item.revision) {
    return failure(409, "REVISION_CONFLICT", "维护事项已更新。", {
      details: { revision: item.revision },
    });
  }
  const adminSummary = { accountId: admin.accountId, displayName: admin.displayName };
  const context = { state, body, item, adminSummary };
  const error = transferActions.has(body.action)
    ? applyTransferAction(context)
    : queueActions.has(body.action)
      ? applyQueueAction(context)
      : updateMaintenanceProgress(context);
  if (error) return error;
  item.revision += 1;
  item.updatedAt = now();
  return ok(200, maintenanceListView(item));
}

const transferActions = new Set([
  "REQUEST_TRANSFER",
  "ACCEPT_TRANSFER",
  "REJECT_TRANSFER",
  "WITHDRAW_TRANSFER",
]);
const queueActions = new Set(["CLAIM", "ASSIGN_FALLBACK", "RETURN_TO_POOL"]);

function applyQueueAction({ state, item, body, adminSummary }) {
  switch (body.action) {
    case "CLAIM":
      item.disposition = "ASSIGNED";
      item.assignee = adminSummary;
      item.allowedActions = ["RETURN_TO_POOL", "UPDATE_PROGRESS", "COMPLETE"];
      pushEvent(state, item.itemId, {
        actor: adminSummary,
        action: "CLAIMED",
        toAssignee: adminSummary,
      });
      break;
    case "ASSIGN_FALLBACK": {
      const target = state.accounts.find((account) => account.accountId === body.targetAccountId);
      if (
        !target ||
        target.role !== "TEACHER" ||
        target.teacherQualificationStatus !== "APPROVED" ||
        target.accountStatus !== "ENABLED"
      ) {
        return failure(400, "ASSIGNEE_NOT_ELIGIBLE", "目标账号不是获批教师。");
      }
      const targetSummary = { accountId: target.accountId, displayName: target.displayName };
      item.disposition = "ASSIGNED";
      item.assignee = targetSummary;
      item.allowedActions = ["REQUEST_TRANSFER", "RETURN_TO_POOL", "UPDATE_PROGRESS", "COMPLETE"];
      pushEvent(state, item.itemId, {
        actor: adminSummary,
        action: "ADMIN_ASSIGNED",
        toAssignee: targetSummary,
        targetUser: targetSummary,
      });
      break;
    }
    case "RETURN_TO_POOL":
      item.assignee = null;
      item.disposition = "SHARED_POOL";
      item.pendingTransfer = null;
      item.allowedActions = ["CLAIM", "ASSIGN_FALLBACK"];
      pushEvent(state, item.itemId, { actor: adminSummary, action: "RETURNED_TO_POOL" });
      break;
  }
}

function applyTransferAction({ state, item, body, adminSummary }) {
  switch (body.action) {
    case "REQUEST_TRANSFER": {
      const target = state.accounts.find((account) => account.accountId === body.targetAccountId);
      if (!target) return failure(400, "TARGET_NOT_MAINTAINER", "目标账号不是当前维护人。");
      const transferId = crypto.randomUUID();
      item.pendingTransfer = {
        transferId,
        targetAccountId: body.targetAccountId,
        targetDisplayName: target.displayName,
        requestedAt: now(),
      };
      item.allowedActions = ["WITHDRAW_TRANSFER", "RETURN_TO_POOL", "UPDATE_PROGRESS", "COMPLETE"];
      pushEvent(state, item.itemId, {
        actor: adminSummary,
        action: "TRANSFER_REQUESTED",
        transferId,
        targetUser: { accountId: target.accountId, displayName: target.displayName },
      });
      break;
    }
    case "ACCEPT_TRANSFER":
    case "REJECT_TRANSFER": {
      if (!item.pendingTransfer || item.pendingTransfer.transferId !== body.transferId) {
        return failure(409, "TRANSFER_NOT_PENDING", "移交请求不是当前待确认请求。");
      }
      const target = state.accounts.find(
        (account) => account.accountId === item.pendingTransfer.targetAccountId,
      );
      const targetSummary = target
        ? { accountId: target.accountId, displayName: target.displayName }
        : adminSummary;
      const action = body.action;
      item.pendingTransfer = null;
      if (action === "ACCEPT_TRANSFER") {
        item.assignee = targetSummary;
        item.disposition = "ASSIGNED";
        item.allowedActions = ["RETURN_TO_POOL", "UPDATE_PROGRESS", "COMPLETE"];
      } else {
        item.allowedActions = ["RETURN_TO_POOL", "UPDATE_PROGRESS", "COMPLETE"];
      }
      pushEvent(state, item.itemId, {
        actor: adminSummary,
        action: action === "ACCEPT_TRANSFER" ? "TRANSFER_ACCEPTED" : "TRANSFER_REJECTED",
        transferId: body.transferId,
        toAssignee: action === "ACCEPT_TRANSFER" ? targetSummary : item.assignee,
      });
      break;
    }
    case "WITHDRAW_TRANSFER": {
      if (!item.pendingTransfer || item.pendingTransfer.transferId !== body.transferId) {
        return failure(409, "TRANSFER_NOT_PENDING", "移交请求不是当前待确认请求。");
      }
      const transferId = item.pendingTransfer.transferId;
      item.pendingTransfer = null;
      item.allowedActions = ["REQUEST_TRANSFER", "RETURN_TO_POOL", "UPDATE_PROGRESS", "COMPLETE"];
      pushEvent(state, item.itemId, {
        actor: adminSummary,
        action: "TRANSFER_WITHDRAWN",
        transferId,
      });
      break;
    }
  }
}

function updateMaintenanceProgress({ state, item, body, adminSummary }) {
  switch (body.action) {
    case "UPDATE_PROGRESS":
      if (typeof body.progress !== "string" || body.progress.trim() === "") {
        return failure(400, "INVALID_ACTION", "处理进展不能为空。");
      }
      item.progress = body.progress.trim();
      pushEvent(state, item.itemId, {
        actor: adminSummary,
        action: "PROGRESS_UPDATED",
        progress: item.progress,
      });
      break;
    case "COMPLETE":
      if (typeof body.conclusion !== "string" || body.conclusion.trim() === "") {
        return failure(400, "INVALID_ACTION", "办结结论不能为空。");
      }
      item.conclusion = body.conclusion.trim();
      item.status = "CLOSED";
      item.closedAt = now();
      item.disposition = null;
      item.assignee = null;
      item.pendingTransfer = null;
      item.allowedActions = [];
      pushEvent(state, item.itemId, {
        actor: adminSummary,
        action: "COMPLETED",
        conclusion: item.conclusion,
      });
      break;
    default:
      return failure(400, "INVALID_ACTION", "Unsupported maintenance action.");
  }
}
