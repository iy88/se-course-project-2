// Controlled fixtures for user notifications, course maintenance, my feedback and source
// detail re-queries. Each spec installs this after the account double so its routes win.

const TEACHER_ID = "00000000-0000-4000-8000-000000000002";
const OTHER_TEACHER_ID = "00000000-0000-4000-8000-000000000006";

export const USER_ACTIVITY_IDS = {
  maintenance: {
    shared: "aaaaaaaa-2222-4222-8222-000000000001",
    transfer: "aaaaaaaa-2222-4222-8222-000000000002",
    closed: "aaaaaaaa-2222-4222-8222-000000000003",
  },
  transfers: {
    original: "bbbbbbbb-2222-4222-8222-000000000001",
    newer: "bbbbbbbb-2222-4222-8222-000000000002",
  },
  feedback: "dddddddd-2222-4222-8222-000000000001",
  notifications: {
    maintenanceTransfer: "11111111-2222-4222-8222-000000000001",
    maintenancePool: "11111111-2222-4222-8222-000000000002",
    feedbackReplied: "11111111-2222-4222-8222-000000000003",
    unknown: "11111111-2222-4222-8222-000000000004",
    feedbackRead: "11111111-2222-4222-8222-000000000005",
  },
};

const TEACHER = { accountId: TEACHER_ID, displayName: "示例教师" };
const OTHER_TEACHER = { accountId: OTHER_TEACHER_ID, displayName: "示例维护教师" };
const ADMIN = { id: "00000000-0000-4000-8000-000000000004", name: "示例管理员", role: "ADMIN" };

function paginate(rows, query) {
  const page = Math.max(1, Number(query.page ?? 1));
  const size = Math.max(1, Number(query.size ?? 20));
  const start = (page - 1) * size;
  return { items: rows.slice(start, start + size), page, size, total: rows.length };
}

function seedNotifications() {
  return [
    {
      notificationId: USER_ACTIVITY_IDS.notifications.maintenanceTransfer,
      subjectType: "COURSE_MAINTENANCE_ITEM",
      subjectId: USER_ACTIVITY_IDS.maintenance.transfer,
      eventType: "COURSE_TRANSFER_REQUESTED",
      transferId: USER_ACTIVITY_IDS.transfers.original,
      summary: "收到课程维护事项移交请求",
      createdAt: "2026-12-04T21:10:00+08:00",
      readAt: null,
    },
    {
      notificationId: USER_ACTIVITY_IDS.notifications.maintenancePool,
      subjectType: "COURSE_MAINTENANCE_ITEM",
      subjectId: USER_ACTIVITY_IDS.maintenance.shared,
      eventType: "COURSE_POOL_AVAILABLE",
      summary: "有课程维护事项等待接手",
      createdAt: "2026-12-04T20:30:00+08:00",
      readAt: null,
    },
    {
      notificationId: USER_ACTIVITY_IDS.notifications.feedbackReplied,
      subjectType: "FEEDBACK",
      subjectId: USER_ACTIVITY_IDS.feedback,
      eventType: "FEEDBACK_REPLIED",
      summary: "你的反馈已回复",
      createdAt: "2026-12-04T19:05:00+08:00",
      readAt: null,
    },
    {
      notificationId: USER_ACTIVITY_IDS.notifications.unknown,
      subjectType: "FUTURE_SOURCE",
      subjectId: "99999999-2222-4222-8222-000000000004",
      eventType: "FUTURE_EVENT",
      summary: "未来通知类型",
      createdAt: "2026-12-04T18:30:00+08:00",
      readAt: null,
    },
    {
      notificationId: USER_ACTIVITY_IDS.notifications.feedbackRead,
      subjectType: "FEEDBACK",
      subjectId: USER_ACTIVITY_IDS.feedback,
      eventType: "FEEDBACK_REPLIED",
      summary: "你的反馈已回复",
      createdAt: "2026-12-04T18:05:00+08:00",
      readAt: "2026-12-04T18:07:00+08:00",
    },
  ];
}

function seedMaintenance() {
  return {
    [USER_ACTIVITY_IDS.maintenance.shared]: {
      itemId: USER_ACTIVITY_IDS.maintenance.shared,
      courseId: "cccccccc-2222-4222-8222-000000000001",
      courseName: "示例课程 · 共享池",
      sourceReviewRequestId: "dddddddd-2222-4222-8222-000000000002",
      requirement: "调整课程目录章节顺序",
      disposition: "SHARED_POOL",
      status: "OPEN",
      assignee: null,
      revision: 2,
      progress: null,
      conclusion: null,
      pendingTransfer: null,
      transferCandidates: [],
      allowedActions: ["CLAIM"],
      createdAt: "2026-12-02T02:00:00Z",
      updatedAt: "2026-12-02T02:00:00Z",
      closedAt: null,
    },
    [USER_ACTIVITY_IDS.maintenance.transfer]: {
      itemId: USER_ACTIVITY_IDS.maintenance.transfer,
      courseId: "cccccccc-2222-4222-8222-000000000002",
      courseName: "示例课程 · 移交",
      sourceReviewRequestId: "dddddddd-2222-4222-8222-000000000003",
      requirement: "更新节正文引用",
      disposition: "ASSIGNED",
      status: "OPEN",
      assignee: OTHER_TEACHER,
      revision: 4,
      progress: "正在核对引用位置",
      conclusion: null,
      pendingTransfer: {
        transferId: USER_ACTIVITY_IDS.transfers.newer,
        targetAccountId: TEACHER_ID,
        targetDisplayName: TEACHER.displayName,
        requestedAt: "2026-12-04T02:00:00Z",
      },
      transferCandidates: [],
      allowedActions: ["ACCEPT_TRANSFER", "REJECT_TRANSFER"],
      createdAt: "2026-12-01T02:00:00Z",
      updatedAt: "2026-12-04T02:00:00Z",
      closedAt: null,
    },
    [USER_ACTIVITY_IDS.maintenance.closed]: {
      itemId: USER_ACTIVITY_IDS.maintenance.closed,
      courseId: "cccccccc-2222-4222-8222-000000000003",
      courseName: "示例课程 · 已办结",
      sourceReviewRequestId: "dddddddd-2222-4222-8222-000000000004",
      requirement: "修正课程简介",
      disposition: null,
      status: "CLOSED",
      assignee: null,
      revision: 3,
      progress: "已修改课程简介",
      conclusion: "已补充课程简介说明",
      pendingTransfer: null,
      transferCandidates: [],
      allowedActions: [],
      createdAt: "2026-11-28T02:00:00Z",
      updatedAt: "2026-12-03T02:00:00Z",
      closedAt: "2026-12-03T02:00:00Z",
    },
  };
}

function seedMaintenanceEvents() {
  return {
    [USER_ACTIVITY_IDS.maintenance.shared]: [
      {
        seq: 1,
        occurredAt: "2026-12-02T02:00:00Z",
        actorType: "SYSTEM",
        action: "CREATED",
        reason: "调整课程目录章节顺序",
      },
    ],
    [USER_ACTIVITY_IDS.maintenance.transfer]: [
      {
        seq: 1,
        occurredAt: "2026-12-04T02:00:00Z",
        actorType: "USER",
        actor: OTHER_TEACHER,
        action: "TRANSFER_REQUESTED",
        transferId: USER_ACTIVITY_IDS.transfers.newer,
        targetUser: TEACHER,
      },
    ],
    [USER_ACTIVITY_IDS.maintenance.closed]: [
      {
        seq: 1,
        occurredAt: "2026-12-03T02:00:00Z",
        actorType: "USER",
        actor: TEACHER,
        action: "COMPLETED",
        conclusion: "已补充课程简介说明",
      },
    ],
  };
}

function seedFeedback() {
  return {
    feedbackId: USER_ACTIVITY_IDS.feedback,
    type: "section_content",
    stage: "replied",
    revision: 2,
    targetType: "section",
    assignee: ADMIN,
    transferReason: null,
    conclusion: {
      result: "已核对并修正引用",
      basis: "依据正文与资料第 3 页",
      needRevision: true,
      recordedAt: "2026-12-03T02:00:00Z",
    },
    evidenceSummary: {
      count: 2,
      versionId: "eeeeeeee-2222-4222-8222-000000000001",
    },
    targetVersion: "eeeeeeee-2222-4222-8222-000000000001",
    description: "正文引用与资料不一致",
    disputes: [],
    canDispute: true,
    materialRevisions: [],
  };
}

function notificationView(entry) {
  return { ...entry, read: entry.readAt !== null, readAt: entry.readAt ?? null };
}

export function createUserActivityDouble(options = {}) {
  const accountState = options.accountState;
  const state = {
    notifications: seedNotifications(),
    notificationRequests: [],
    notificationReadCalls: [],
    maintenance: seedMaintenance(),
    maintenanceEvents: seedMaintenanceEvents(),
    maintenanceListRequests: [],
    maintenanceActionCalls: [],
    feedbacks: { [USER_ACTIVITY_IDS.feedback]: seedFeedback() },
    feedbackList: [
      {
        feedbackId: USER_ACTIVITY_IDS.feedback,
        type: "section_content",
        stage: "replied",
        revision: 2,
        targetType: "section",
        targetLabel: "示例课程 · 第 1 节",
        updatedAt: "2026-12-03T02:00:00Z",
        handler: ADMIN,
      },
    ],
    disputeCalls: [],
    failures: {},
  };

  function signedIn() {
    return !accountState || Boolean(accountState.signedInEmail);
  }

  async function failureFor(scope, route) {
    const injected = state.failures[scope];
    if (!injected) return false;
    if (injected.once) delete state.failures[scope];
    await route.fulfill({
      status: injected.status,
      json: { code: injected.code, message: injected.message },
    });
    return true;
  }

  function addEvent(itemId, event) {
    const list = state.maintenanceEvents[itemId] ?? [];
    const seq = list.reduce((max, entry) => Math.max(max, entry.seq), 0) + 1;
    list.push({ seq, occurredAt: "2026-12-07T02:00:00Z", actorType: "USER", ...event });
    state.maintenanceEvents[itemId] = list;
  }

  async function attach(page) {
    await attachNotifications(page, { state, signedIn, failureFor });
    await attachMaintenance(page, { state, signedIn, failureFor, addEvent });
    await attachFeedback(page, { state, signedIn, failureFor });
  }

  return {
    state,
    ids: USER_ACTIVITY_IDS,
    attach,
    fail(scope, injected) {
      state.failures[scope] = injected;
    },
    clearFailure(scope) {
      delete state.failures[scope];
    },
  };
}

function applyMaintenanceAction(state, addEvent, route, itemId) {
  const request = route.request();
  const body = request.postDataJSON() ?? {};
  const idempotencyKey = request.headers()["idempotency-key"];
  state.maintenanceActionCalls.push({ itemId, body, idempotencyKey });
  if (!idempotencyKey) {
    return route.fulfill({
      status: 400,
      json: { code: "INVALID_REQUEST", message: "缺少 Idempotency-Key。" },
    });
  }
  const item = state.maintenance[itemId];
  if (!item) {
    return route.fulfill({
      status: 404,
      json: { code: "MAINTENANCE_ITEM_NOT_FOUND", message: "维护事项不存在。" },
    });
  }
  if (item.status !== "OPEN") {
    return route.fulfill({ status: 409, json: { code: "ITEM_CLOSED", message: "事项已办结。" } });
  }
  if (body.expectedRevision !== item.revision) {
    return route.fulfill({
      status: 409,
      json: {
        code: "REVISION_CONFLICT",
        message: "维护事项已更新。",
        details: { revision: item.revision },
      },
    });
  }
  if (transferActions.has(body.action)) {
    if (!applyTransferAction(addEvent, itemId, item, body)) {
      return route.fulfill({
        status: 409,
        json: { code: "TRANSFER_NOT_PENDING", message: "移交请求不是当前待确认请求。" },
      });
    }
  } else {
    const problem = applyItemAction(addEvent, itemId, item, body);
    if (problem) return route.fulfill(problem);
  }
  item.transferCandidates = item.allowedActions.includes("REQUEST_TRANSFER")
    ? [{ ...OTHER_TEACHER, email: "other@example.test" }]
    : [];
  item.revision += 1;
  item.updatedAt = "2026-12-07T02:00:00Z";
  return route.fulfill({ status: 200, json: item });
}

function applyItemAction(addEvent, itemId, item, body) {
  switch (body.action) {
    case "CLAIM":
      item.disposition = "ASSIGNED";
      item.assignee = TEACHER;
      item.allowedActions = ["REQUEST_TRANSFER", "RETURN_TO_POOL", "UPDATE_PROGRESS", "COMPLETE"];
      addEvent(itemId, { actor: TEACHER, action: "CLAIMED", toAssignee: TEACHER });
      break;
    case "RETURN_TO_POOL":
      item.assignee = null;
      item.disposition = "SHARED_POOL";
      item.pendingTransfer = null;
      item.allowedActions = ["CLAIM"];
      addEvent(itemId, { actor: TEACHER, action: "RETURNED_TO_POOL" });
      break;
    case "UPDATE_PROGRESS":
      item.progress = String(body.progress ?? "").trim();
      addEvent(itemId, {
        actor: TEACHER,
        action: "PROGRESS_UPDATED",
        progress: item.progress,
        fromAssignee: item.assignee,
        toAssignee: item.assignee,
      });
      break;
    case "COMPLETE":
      item.conclusion = String(body.conclusion ?? "").trim();
      item.status = "CLOSED";
      item.closedAt = "2026-12-07T02:00:00Z";
      item.disposition = null;
      item.assignee = null;
      item.pendingTransfer = null;
      item.allowedActions = [];
      addEvent(itemId, { actor: TEACHER, action: "COMPLETED", conclusion: item.conclusion });
      break;
    default:
      return { status: 400, json: { code: "INVALID_ACTION", message: "不支持的操作。" } };
  }
}

const transferActions = new Set([
  "REQUEST_TRANSFER",
  "ACCEPT_TRANSFER",
  "REJECT_TRANSFER",
  "WITHDRAW_TRANSFER",
]);

function applyTransferAction(addEvent, itemId, item, body) {
  switch (body.action) {
    case "REQUEST_TRANSFER": {
      const transferId = "bbbbbbbb-2222-4222-8222-000000000009";
      item.pendingTransfer = {
        transferId,
        targetAccountId: body.targetAccountId,
        targetDisplayName: OTHER_TEACHER.displayName,
        requestedAt: "2026-12-07T02:00:00Z",
      };
      item.allowedActions = ["WITHDRAW_TRANSFER", "RETURN_TO_POOL", "UPDATE_PROGRESS", "COMPLETE"];
      addEvent(itemId, {
        actor: TEACHER,
        action: "TRANSFER_REQUESTED",
        transferId,
        targetUser: OTHER_TEACHER,
      });
      break;
    }
    case "ACCEPT_TRANSFER":
    case "REJECT_TRANSFER": {
      if (!item.pendingTransfer || item.pendingTransfer.transferId !== body.transferId) {
        return false;
      }
      const transferId = body.transferId;
      item.pendingTransfer = null;
      if (body.action === "ACCEPT_TRANSFER") {
        item.assignee = TEACHER;
        item.disposition = "ASSIGNED";
        item.allowedActions = ["RETURN_TO_POOL", "UPDATE_PROGRESS", "COMPLETE"];
      } else {
        item.allowedActions = ["RETURN_TO_POOL", "UPDATE_PROGRESS", "COMPLETE"];
      }
      addEvent(itemId, {
        actor: TEACHER,
        action: body.action === "ACCEPT_TRANSFER" ? "TRANSFER_ACCEPTED" : "TRANSFER_REJECTED",
        transferId,
        toAssignee: item.assignee,
      });
      break;
    }
    case "WITHDRAW_TRANSFER": {
      if (!item.pendingTransfer || item.pendingTransfer.transferId !== body.transferId) {
        return false;
      }
      const transferId = body.transferId;
      item.pendingTransfer = null;
      item.allowedActions = ["REQUEST_TRANSFER", "RETURN_TO_POOL", "UPDATE_PROGRESS", "COMPLETE"];
      addEvent(itemId, { actor: TEACHER, action: "TRANSFER_WITHDRAWN", transferId });
      break;
    }
  }
  return true;
}

async function attachNotifications(page, { state, signedIn, failureFor }) {
  await page.route(/\/api\/v1\/notifications(?:\?.*)?$/u, async (route) => {
    if (!signedIn())
      return route.fulfill({
        status: 401,
        json: { code: "AUTHENTICATION_REQUIRED", message: "需要登录。" },
      });
    if (route.request().method() !== "GET") return route.fulfill({ status: 405 });
    if (await failureFor("notifications", route)) return;
    const url = new URL(route.request().url());
    const query = Object.fromEntries(url.searchParams);
    state.notificationRequests.push(query);
    let rows = [...state.notifications].sort(
      (left, right) =>
        right.createdAt.localeCompare(left.createdAt) ||
        right.notificationId.localeCompare(left.notificationId),
    );
    if (query.unreadOnly === "true") rows = rows.filter((entry) => entry.readAt === null);
    const pageResult = paginate(rows, query);
    return route.fulfill({
      status: 200,
      json: { ...pageResult, items: pageResult.items.map(notificationView) },
    });
  });
  await page.route(/\/api\/v1\/notifications\/unread-count$/u, async (route) => {
    if (!signedIn())
      return route.fulfill({
        status: 401,
        json: { code: "AUTHENTICATION_REQUIRED", message: "需要登录。" },
      });
    if (await failureFor("unreadCount", route)) return;
    return route.fulfill({
      status: 200,
      json: { unreadCount: state.notifications.filter((entry) => entry.readAt === null).length },
    });
  });
  await page.route(/\/api\/v1\/notifications\/([0-9a-f-]+)\/read$/u, async (route) => {
    if (!signedIn())
      return route.fulfill({
        status: 401,
        json: { code: "AUTHENTICATION_REQUIRED", message: "需要登录。" },
      });
    if (await failureFor("markRead", route)) return;
    const match = /\/notifications\/([0-9a-f-]+)\/read$/u.exec(
      new URL(route.request().url()).pathname,
    );
    const entry = state.notifications.find((item) => item.notificationId === match?.[1]);
    if (!entry)
      return route.fulfill({
        status: 404,
        json: { code: "NOTIFICATION_NOT_FOUND", message: "通知不存在。" },
      });
    if (entry.readAt === null) entry.readAt = "2026-12-04T21:12:00+08:00";
    state.notificationReadCalls.push({ notificationId: entry.notificationId });
    return route.fulfill({
      status: 200,
      json: { notificationId: entry.notificationId, readAt: entry.readAt },
    });
  });
}

async function attachMaintenance(page, { state, signedIn, failureFor, addEvent }) {
  await page.route(/\/api\/v1\/maintenance-items(?:\?.*)?$/u, async (route) => {
    if (!signedIn())
      return route.fulfill({
        status: 401,
        json: { code: "AUTHENTICATION_REQUIRED", message: "需要登录。" },
      });
    if (await failureFor("maintenanceList", route)) return;
    const query = Object.fromEntries(new URL(route.request().url()).searchParams);
    state.maintenanceListRequests.push(query);
    const status = query.status ?? "OPEN";
    let rows = Object.values(state.maintenance).filter((entry) => entry.status === status);
    if (query.disposition) rows = rows.filter((entry) => entry.disposition === query.disposition);
    rows = rows.map((item) => ({ ...item, transferCandidates: [] }));
    return route.fulfill({ status: 200, json: paginate(rows, query) });
  });
  await page.route(/\/api\/v1\/maintenance-items\/([0-9a-f-]+)$/u, async (route) => {
    if (!signedIn())
      return route.fulfill({
        status: 401,
        json: { code: "AUTHENTICATION_REQUIRED", message: "需要登录。" },
      });
    if (await failureFor("maintenanceDetail", route)) return;
    const match = /\/maintenance-items\/([0-9a-f-]+)$/u.exec(
      new URL(route.request().url()).pathname,
    );
    const item = state.maintenance[match?.[1]];
    return item
      ? route.fulfill({ status: 200, json: item })
      : route.fulfill({
          status: 404,
          json: { code: "MAINTENANCE_ITEM_NOT_FOUND", message: "维护事项不存在。" },
        });
  });
  await page.route(
    /\/api\/v1\/maintenance-items\/([0-9a-f-]+)\/history(?:\?.*)?$/u,
    async (route) => {
      if (!signedIn())
        return route.fulfill({
          status: 401,
          json: { code: "AUTHENTICATION_REQUIRED", message: "需要登录。" },
        });
      if (await failureFor("maintenanceHistory", route)) return;
      const match = /\/maintenance-items\/([0-9a-f-]+)\/history$/u.exec(
        new URL(route.request().url()).pathname,
      );
      const itemId = match?.[1];
      if (!itemId || !state.maintenance[itemId]) {
        return route.fulfill({
          status: 404,
          json: { code: "MAINTENANCE_ITEM_NOT_FOUND", message: "维护事项不存在。" },
        });
      }
      const query = Object.fromEntries(new URL(route.request().url()).searchParams);
      return route.fulfill({
        status: 200,
        json: paginate(state.maintenanceEvents[itemId] ?? [], query),
      });
    },
  );
  await page.route(/\/api\/v1\/maintenance-items\/([0-9a-f-]+)\/actions$/u, async (route) => {
    if (await failureFor("maintenanceAction", route)) return;
    const match = /\/maintenance-items\/([0-9a-f-]+)\/actions$/u.exec(
      new URL(route.request().url()).pathname,
    );
    return applyMaintenanceAction(state, addEvent, route, match?.[1]);
  });
  await page.route(/\/api\/v1\/courses\/([0-9a-f-]+)\/draft$/u, async (route) =>
    route.fulfill({
      status: 200,
      json: {
        courseId: USER_ACTIVITY_IDS.maintenance.shared,
        name: "示例课程 · 共享池",
        intro: "",
        draftRevision: 1,
        maintainers: [TEACHER, OTHER_TEACHER],
        chapters: [],
        bindings: [],
        published: null,
        openReviewRequest: null,
        pendingOfflineRequest: null,
      },
    }),
  );
}

async function attachFeedback(page, { state, signedIn, failureFor }) {
  await page.route(/\/api\/v1\/feedbacks(?:\?.*)?$/u, async (route) => {
    if (!signedIn())
      return route.fulfill({
        status: 401,
        json: { code: "AUTHENTICATION_REQUIRED", message: "需要登录。" },
      });
    if (route.request().method() !== "GET") return route.fulfill({ status: 405 });
    if (await failureFor("feedbackList", route)) return;
    const query = Object.fromEntries(new URL(route.request().url()).searchParams);
    let rows = state.feedbackList;
    if (query.stage) rows = rows.filter((entry) => entry.stage === query.stage);
    return route.fulfill({ status: 200, json: paginate(rows, query) });
  });
  await page.route(/\/api\/v1\/feedbacks\/([0-9a-f-]+)$/u, async (route) => {
    if (!signedIn())
      return route.fulfill({
        status: 401,
        json: { code: "AUTHENTICATION_REQUIRED", message: "需要登录。" },
      });
    if (await failureFor("feedbackDetail", route)) return;
    const match = /\/feedbacks\/([0-9a-f-]+)$/u.exec(new URL(route.request().url()).pathname);
    const item = state.feedbacks[match?.[1]];
    return item
      ? route.fulfill({ status: 200, json: item })
      : route.fulfill({ status: 404, json: { code: "FB-4404", message: "反馈不存在或不可见。" } });
  });
  await page.route(/\/api\/v1\/feedbacks\/([0-9a-f-]+)\/disputes$/u, async (route) => {
    if (!signedIn())
      return route.fulfill({
        status: 401,
        json: { code: "AUTHENTICATION_REQUIRED", message: "需要登录。" },
      });
    if (await failureFor("feedbackDispute", route)) return;
    const match = /\/feedbacks\/([0-9a-f-]+)\/disputes$/u.exec(
      new URL(route.request().url()).pathname,
    );
    const item = state.feedbacks[match?.[1]];
    if (!item)
      return route.fulfill({
        status: 404,
        json: { code: "FB-4404", message: "反馈不存在或不可见。" },
      });
    const body = route.request().postDataJSON() ?? {};
    const reason = String(body.reason ?? "").trim();
    if (!reason)
      return route.fulfill({
        status: 422,
        json: { code: "INPUT_INVALID", message: "请填写异议说明。" },
      });
    state.disputeCalls.push({
      feedbackId: item.feedbackId,
      body,
      headers: route.request().headers(),
    });
    item.stage = "in_progress";
    item.canDispute = false;
    item.revision += 1;
    item.disputes = [...(item.disputes ?? []), { reason, disputedAt: "2026-12-07T02:00:00Z" }];
    const listed = state.feedbackList.find((entry) => entry.feedbackId === item.feedbackId);
    if (listed) {
      listed.stage = item.stage;
      listed.revision = item.revision;
    }
    return route.fulfill({
      status: 200,
      json: { stage: "in_progress", assignee: item.assignee, disputeCount: item.disputes.length },
    });
  });
}
