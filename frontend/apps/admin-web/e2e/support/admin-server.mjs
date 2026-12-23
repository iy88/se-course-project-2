// In-memory model of the account and teacher-application endpoints this SPA calls. It follows the
// published contract for A-00, A-02/A-03/A-04, A-08—A-16, A-18 and A-19: entry context with a
// CSRF token, session recovery, invitations, account listing, status changes, teacher application
// decisions and the shared route table. Model usage, feedback and statistics handlers live in their
// own modules. Nothing is persisted; every scenario starts from the same seed.

import { failure, isFailure, now, ok, paginate, requireAdmin, sessionAccount } from "./http.mjs";
import {
  list as listModelCalls,
  MODEL_CALL_IDS,
  seedModelCalls,
  summary as modelUsageSummary,
} from "./model-usage-api.mjs";
import {
  assignment as assignFeedback,
  assignmentCandidates,
  acceptance as acceptFeedback,
  byId as feedbackById,
  conclusions as concludeFeedback,
  detail as feedbackDetail,
  FEEDBACK_IDS,
  inbox as listFeedbackInbox,
  seedFeedback,
} from "./feedback-api.mjs";
import {
  MAINTENANCE_IDS,
  maintenanceDetail,
  maintenanceHistory,
  maintainerAction,
  listMaintenance,
  seedMaintenance,
} from "./maintenance-api.mjs";
import {
  NOTIFICATION_IDS,
  TRANSFER_IDS,
  listNotifications,
  markRead,
  seedNotifications,
  unreadCount,
} from "./notification-api.mjs";
import {
  courseCatalog,
  courseDetail,
  feedback as readFeedbackStatistics,
  learning as readLearningStatistics,
  materialCatalog,
  materialDetail,
  objects as readObjectStatistics,
  STATISTICS_OBJECT_IDS,
} from "./statistics-api.mjs";

export const MOCK_ENTRY_TOKEN = "admin-entry-token";
export const MOCK_PASSWORD = "mock-pass-1234";

const LIMITS = { passwordMinLength: 12, passwordMaxLength: 256, displayNameMaxLength: 64 };
const ENTRY_TTL_MS = 30 * 60 * 1000;
const INVITATION_TTL_MS = 7 * 24 * 60 * 60 * 1000;
const DAY_MS = 24 * 60 * 60 * 1000;
const CREATED_AT = "2026-11-01T02:00:00Z";

const ADMIN_ID = "11111111-1111-4111-8111-111111111111";
const STUDENT_ID = "22222222-2222-4222-8222-222222222222";
const TEACHER_ID = "33333333-3333-4333-8333-333333333333";
const DISABLED_ID = "44444444-4444-4444-8444-444444444444";
const APPLICANT_ID = "55555555-5555-4555-8555-555555555555";
const PENDING_APPLICATION_ID = "77777777-7777-4777-8777-777777777777";
const DECIDED_APPLICATION_ID = "88888888-8888-4888-8888-888888888888";

const ACCOUNT_IDS = {
  admin: ADMIN_ID,
  student: STUDENT_ID,
  teacher: TEACHER_ID,
  disabled: DISABLED_ID,
  applicant: APPLICANT_ID,
  pendingApplication: PENDING_APPLICATION_ID,
  decidedApplication: DECIDED_APPLICATION_ID,
};

function rateLimited(code, message, seconds) {
  return failure(429, code, message, {}, { "Retry-After": String(seconds) });
}

function injectedResponse(injected) {
  return injected.status === 429
    ? rateLimited(injected.code, injected.message, injected.retryAfterSeconds ?? 30)
    : failure(injected.status, injected.code, injected.message);
}

/** Reads an injected failure once for the requested scope, then clears it. */
function takeFailure(state, scope) {
  if (!state.failure || state.failure.scope !== scope) {
    return undefined;
  }
  const { failure: injected } = state;
  state.failure = undefined;
  return injected;
}

function accessLevelFor(role, qualificationStatus, accountStatus) {
  if (accountStatus === "DISABLED") return "DISABLED";
  if (role === "ADMIN") return "ADMIN";
  if (qualificationStatus === "APPROVED") return "TEACHER";
  return qualificationStatus === "PENDING" ? "PENDING_TEACHER" : "STUDENT";
}

function makeAccount(seed) {
  const accountStatus = seed.accountStatus ?? "ENABLED";
  return {
    accountId: seed.accountId,
    email: seed.email,
    displayName: seed.displayName,
    role: seed.role,
    teacherQualificationStatus: seed.teacherQualificationStatus,
    accountStatus,
    accessLevel: accessLevelFor(seed.role, seed.teacherQualificationStatus, accountStatus),
    hasAvatar: seed.hasAvatar ?? false,
    revision: seed.revision ?? 1,
    createdAt: CREATED_AT,
    updatedAt: CREATED_AT,
  };
}

const SEED_ACCOUNTS = [
  {
    accountId: ADMIN_ID,
    email: "admin@example.test",
    displayName: "示例管理员",
    role: "ADMIN",
    teacherQualificationStatus: "APPROVED",
  },
  {
    accountId: STUDENT_ID,
    email: "student@example.test",
    displayName: "示例学生",
    role: "STUDENT",
    teacherQualificationStatus: "NONE",
  },
  {
    accountId: TEACHER_ID,
    email: "teacher@example.test",
    displayName: "示例教师",
    role: "TEACHER",
    teacherQualificationStatus: "APPROVED",
  },
  {
    accountId: DISABLED_ID,
    email: "disabled@example.test",
    displayName: "示例停用账号",
    role: "STUDENT",
    teacherQualificationStatus: "NONE",
    accountStatus: "DISABLED",
    revision: 2,
  },
  {
    accountId: APPLICANT_ID,
    email: "applicant@example.test",
    displayName: "示例申请人",
    role: "STUDENT",
    teacherQualificationStatus: "PENDING",
    hasAvatar: true,
  },
];

/** Seeds 25 accounts so a page size of 20 always produces a second page. */
function seedAccounts() {
  const rows = [...SEED_ACCOUNTS];
  for (let index = 6; index <= 25; index += 1) {
    rows.push({
      accountId: `66666666-6666-4666-8666-0000${String(index).padStart(4, "0")}`,
      email: `learner${index}@example.test`,
      displayName: `示例学员${index}`,
      role: "STUDENT",
      teacherQualificationStatus: index % 5 === 0 ? "PENDING" : "NONE",
    });
  }
  return rows.map(makeAccount);
}

function seedApplications() {
  return [
    {
      applicationId: PENDING_APPLICATION_ID,
      applicantId: APPLICANT_ID,
      source: "SELF_APPLIED",
      applicationStatus: "PENDING",
      statement: "承担本学期的教学工作",
      submittedAt: "2026-11-20T02:00:00Z",
      revision: 1,
    },
    {
      applicationId: DECIDED_APPLICATION_ID,
      applicantId: TEACHER_ID,
      source: "ADMIN_CREATED",
      applicationStatus: "APPROVED",
      statement: "已有教学经验",
      submittedAt: "2026-11-10T02:00:00Z",
      decidedAt: "2026-11-12T02:00:00Z",
      decidedBy: { accountId: ADMIN_ID, displayName: "示例管理员", role: "ADMIN" },
      revision: 2,
    },
  ];
}

function seedInvitations() {
  return [
    {
      invitationId: "aaaaaaaa-aaaa-4aaa-8aaa-000000000001",
      email: "pending.teacher@example.test",
      invitationStatus: "PENDING",
      cancellable: true,
      createdAt: "2026-12-06T02:00:00Z",
      expiresAt: "2026-12-07T08:00:00Z",
    },
    {
      invitationId: "aaaaaaaa-aaaa-4aaa-8aaa-000000000002",
      email: "teacher.invited@example.test",
      invitationStatus: "ACCEPTED",
      cancellable: false,
      createdAt: "2026-11-20T02:00:00Z",
      expiresAt: "2026-11-21T02:00:00Z",
      acceptedAt: "2026-11-20T03:00:00Z",
      acceptedAccountId: TEACHER_ID,
    },
    {
      invitationId: "aaaaaaaa-aaaa-4aaa-8aaa-000000000003",
      email: "expired.teacher@example.test",
      invitationStatus: "EXPIRED",
      cancellable: true,
      createdAt: "2026-11-18T02:00:00Z",
      expiresAt: "2026-11-19T02:00:00Z",
    },
    {
      invitationId: "aaaaaaaa-aaaa-4aaa-8aaa-000000000004",
      email: "cancelled.teacher@example.test",
      invitationStatus: "CANCELLED",
      cancellable: false,
      createdAt: "2026-11-17T02:00:00Z",
      expiresAt: "2026-11-18T02:00:00Z",
    },
  ];
}

function sortAccounts(rows, sort) {
  const [key, direction] = sort.split(",");
  const factor = direction === "asc" ? 1 : -1;
  return [...rows].sort((left, right) => {
    if (left[key] === right[key]) {
      return left.accountId.localeCompare(right.accountId);
    }
    return left[key] < right[key] ? -factor : factor;
  });
}

function matchesText(account, text) {
  const needle = text.toLowerCase();
  return (
    account.email.toLowerCase().includes(needle) ||
    account.displayName.toLowerCase().includes(needle)
  );
}

function identityView(state, account) {
  return {
    accountId: account.accountId,
    displayName: account.displayName,
    email: account.email,
    accessLevel: account.accessLevel === "DISABLED" ? "STUDENT" : account.accessLevel,
    role: account.role,
    teacherQualificationStatus: account.teacherQualificationStatus,
    accountStatus: "ENABLED",
    revision: account.revision,
    session: {
      issuedAt: state.issuedAt,
      absoluteExpiresAt: new Date(Date.parse(state.issuedAt) + 30 * DAY_MS).toISOString(),
      idleExpiresAt: new Date(Date.parse(state.issuedAt) + 7 * DAY_MS).toISOString(),
    },
  };
}

function applicationView(accounts, application) {
  const applicant = accounts.find((row) => row.accountId === application.applicantId);
  return {
    applicationId: application.applicationId,
    applicant: {
      accountId: applicant.accountId,
      displayName: applicant.displayName,
      email: applicant.email,
      hasAvatar: applicant.hasAvatar,
    },
    source: application.source,
    applicationStatus: application.applicationStatus,
    statement: application.statement,
    ...(application.rejectionReason ? { rejectionReason: application.rejectionReason } : {}),
    submittedAt: application.submittedAt,
    ...(application.decidedAt ? { decidedAt: application.decidedAt } : {}),
    ...(application.decidedBy ? { decidedBy: application.decidedBy } : {}),
    revision: application.revision,
  };
}

function accountById(state, accountId) {
  return state.accounts.find((account) => account.accountId === accountId);
}

function accountByEmail(state, email) {
  return state.accounts.find((account) => account.email === email);
}

function nextIssuedAt(state) {
  const issuedAt = new Date(Date.parse(now()) + state.signInCount * 1000).toISOString();
  state.signInCount += 1;
  return issuedAt;
}

function entryContext(state) {
  const injected = takeFailure(state, "entry");
  if (injected) return injectedResponse(injected);
  return ok(200, {
    csrfToken: MOCK_ENTRY_TOKEN,
    expiresAt: new Date(Date.parse(now()) + ENTRY_TTL_MS).toISOString(),
    limits: LIMITS,
  });
}

function signIn(state, request) {
  const injected = takeFailure(state, "signIn");
  if (injected) return injectedResponse(injected);
  if (request.headers["x-csrf-token"] !== MOCK_ENTRY_TOKEN) {
    return failure(403, "CSRF_INVALID", "入口上下文无效。");
  }
  const account = accountByEmail(state, request.body?.email ?? "");
  if (!account || request.body?.password !== MOCK_PASSWORD) {
    return failure(401, "INVALID_CREDENTIALS", "邮箱或密码不正确。");
  }
  if (account.accountStatus === "DISABLED") {
    return failure(403, "ACCOUNT_DISABLED", "该账号已停用。");
  }
  state.session = { accountId: account.accountId };
  state.issuedAt = nextIssuedAt(state);
  return ok(200, identityView(state, account));
}

function currentSession(state) {
  const injected = takeFailure(state, "session");
  if (injected) return injectedResponse(injected);
  const account = sessionAccount(state);
  return account
    ? ok(200, identityView(state, account))
    : failure(401, "AUTHENTICATION_REQUIRED", "需要登录。");
}

function requestPasswordReset(state, _request) {
  const injected = takeFailure(state, "resetRequest");
  if (injected) return injectedResponse(injected);
  return ok(202, {
    purpose: "PASSWORD_RESET",
    requests: [
      {
        verificationId: "bbbbbbbb-bbbb-4bbb-8bbb-000000000001",
        expiresAt: new Date(Date.parse(now()) + 10 * 60_000).toISOString(),
      },
    ],
    resendAfterSeconds: 60,
  });
}

function resetPassword(state, request) {
  const injected = takeFailure(state, "resetPassword");
  if (injected) return injectedResponse(injected);
  if (request.body?.code !== "123456") {
    return failure(422, "EMAIL_VERIFICATION_INVALID", "验证码不可使用。");
  }
  return { status: 204 };
}

function ownProfile(state) {
  const account = sessionAccount(state);
  if (!account) return failure(401, "AUTHENTICATION_REQUIRED", "需要登录。");
  return ok(200, {
    accountId: account.accountId,
    displayName: account.displayName,
    email: account.email,
    emailVerifiedAt: now(),
    hasAvatar: account.hasAvatar,
    revision: account.revision,
  });
}

function ownAvatarUrl(state) {
  const account = sessionAccount(state);
  if (!account) return failure(401, "AUTHENTICATION_REQUIRED", "需要登录。");
  if (!account.hasAvatar) return failure(404, "AVATAR_NOT_FOUND", "头像不存在。");
  return ok(200, { url: "https://storage.example.test/avatar.png", expiresAt: now() });
}

function signOut(state) {
  const injected = takeFailure(state, "signOut");
  if (injected) return injectedResponse(injected);
  state.session = null;
  state.issuedAt = null;
  return { status: 204 };
}

function listAccounts(state, request) {
  const admin = requireAdmin(state);
  if (isFailure(admin)) return admin;
  const query = request.query ?? {};
  let rows = state.accounts;
  if (query.query) rows = rows.filter((account) => matchesText(account, query.query));
  if (query.role) rows = rows.filter((account) => account.role === query.role);
  if (query.teacherQualificationStatus) {
    rows = rows.filter(
      (account) => account.teacherQualificationStatus === query.teacherQualificationStatus,
    );
  }
  if (query.accountStatus) {
    rows = rows.filter((account) => account.accountStatus === query.accountStatus);
  }
  return ok(200, paginate(sortAccounts(rows, query.sort ?? "createdAt,desc"), query));
}

function accountDetail(state, request, params) {
  const admin = requireAdmin(state);
  if (isFailure(admin)) return admin;
  const account = accountById(state, params[0]);
  return account ? ok(200, account) : failure(404, "ACCOUNT_NOT_FOUND", "账号不存在。");
}

function accountAvatarUrl(state, request, params) {
  const admin = requireAdmin(state);
  if (isFailure(admin)) return admin;
  const account = accountById(state, params[0]);
  if (!account) return failure(404, "ACCOUNT_NOT_FOUND", "账号不存在。");
  if (!account.hasAvatar) return failure(404, "AVATAR_NOT_FOUND", "头像不存在。");
  return ok(200, { url: "https://storage.example.test/avatar.png", expiresAt: now() });
}

function changeStatus(state, request, params) {
  const admin = requireAdmin(state);
  if (isFailure(admin)) return admin;
  const [accountId, action] = params;
  const account = accountById(state, accountId);
  if (!account) return failure(404, "ACCOUNT_NOT_FOUND", "账号不存在。");
  if (action === "disable" && account.role === "ADMIN") {
    return failure(403, "ADMIN_ACCOUNT_DISABLE_FORBIDDEN", "管理员账号不能被停用。");
  }
  if (request.body?.expectedRevision !== account.revision) {
    return failure(409, "REVISION_CONFLICT", "数据已被其他操作更新。", {
      details: { revision: account.revision },
    });
  }
  account.accountStatus = action === "disable" ? "DISABLED" : "ENABLED";
  account.accessLevel = accessLevelFor(
    account.role,
    account.teacherQualificationStatus,
    account.accountStatus,
  );
  account.revision += 1;
  account.updatedAt = now();
  return ok(200, account);
}

function inviteTeacher(state, request) {
  const admin = requireAdmin(state);
  if (isFailure(admin)) return admin;
  const email = String(request.body?.email ?? "").toLowerCase();
  if (!email.includes("@")) return failure(422, "INPUT_INVALID", "邮箱格式不正确。");
  if (accountByEmail(state, email)) return failure(409, "EMAIL_IN_USE", "该邮箱已有账号。");
  const invitation = {
    invitationId: `aaaaaaaa-aaaa-4aaa-8aaa-00000000000${state.invitations.length + 1}`,
    email,
    invitationStatus: "PENDING",
    cancellable: true,
    createdAt: now(),
    expiresAt: new Date(Date.parse(now()) + INVITATION_TTL_MS).toISOString(),
  };
  state.invitations.push(invitation);
  return ok(202, invitation);
}

function listTeacherInvitations(state, request) {
  const admin = requireAdmin(state);
  if (isFailure(admin)) return admin;
  const query = request.query ?? {};
  const rows = query.invitationStatus
    ? state.invitations.filter(
        (invitation) => invitation.invitationStatus === query.invitationStatus,
      )
    : state.invitations;
  const [field = "createdAt", direction = "desc"] = String(query.sort ?? "createdAt,desc").split(
    ",",
  );
  const factor = direction === "asc" ? 1 : -1;
  const sorted = [...rows].sort((left, right) => {
    if (left[field] === right[field]) {
      return left.invitationId.localeCompare(right.invitationId);
    }
    return left[field] < right[field] ? -factor : factor;
  });
  return ok(200, paginate(sorted, query));
}

function cancelTeacherInvitation(state, request, params) {
  const admin = requireAdmin(state);
  if (isFailure(admin)) return admin;
  const invitation = state.invitations.find((row) => row.invitationId === params[0]);
  if (!invitation) return failure(404, "INVITATION_NOT_FOUND", "教师邀请不存在。");
  if (invitation.invitationStatus === "CANCELLED") return ok(200, invitation);
  if (!invitation.cancellable) {
    return failure(409, "INVITATION_NOT_PENDING", "只有待激活的教师邀请可以取消。");
  }
  invitation.invitationStatus = "CANCELLED";
  invitation.cancellable = false;
  return ok(200, invitation);
}

function listApplications(state, request) {
  const admin = requireAdmin(state);
  if (isFailure(admin)) return admin;
  const query = request.query ?? {};
  let rows = state.applications;
  if (query.applicationStatus) {
    rows = rows.filter((application) => application.applicationStatus === query.applicationStatus);
  }
  const descending = (query.sort ?? "submittedAt,desc") === "submittedAt,desc";
  const sorted = [...rows].sort((left, right) =>
    descending
      ? right.submittedAt.localeCompare(left.submittedAt)
      : left.submittedAt.localeCompare(right.submittedAt),
  );
  const page = paginate(sorted, query);
  return ok(200, {
    ...page,
    items: page.items.map((application) => applicationView(state.accounts, application)),
  });
}

function applicationDetail(state, request, params) {
  const admin = requireAdmin(state);
  if (isFailure(admin)) return admin;
  const application = state.applications.find((row) => row.applicationId === params[0]);
  return application
    ? ok(200, applicationView(state.accounts, application))
    : failure(404, "TEACHER_APPLICATION_NOT_FOUND", "申请不存在。");
}

function decide(state, request, params) {
  const admin = requireAdmin(state);
  if (isFailure(admin)) return admin;
  const [applicationId, action] = params;
  const application = state.applications.find((row) => row.applicationId === applicationId);
  if (!application) return failure(404, "TEACHER_APPLICATION_NOT_FOUND", "申请不存在。");
  if (application.applicationStatus !== "PENDING") {
    return failure(409, "TEACHER_APPLICATION_NOT_PENDING", "该申请已处理。");
  }
  if (request.body?.expectedRevision !== application.revision) {
    return failure(409, "REVISION_CONFLICT", "数据已被其他操作更新。", {
      details: { revision: application.revision },
    });
  }
  if (action === "reject" && !String(request.body?.reason ?? "").trim()) {
    return failure(422, "INPUT_INVALID", "请填写驳回理由。");
  }
  const applicant = accountById(state, application.applicantId);
  application.applicationStatus = action === "approve" ? "APPROVED" : "REJECTED";
  application.revision += 1;
  application.decidedAt = now();
  application.decidedBy = {
    accountId: admin.accountId,
    displayName: admin.displayName,
    role: admin.role,
  };
  if (action === "reject") {
    application.rejectionReason = request.body.reason;
    applicant.teacherQualificationStatus = "REJECTED";
  } else {
    applicant.role = "TEACHER";
    applicant.teacherQualificationStatus = "APPROVED";
  }
  applicant.accessLevel = accessLevelFor(
    applicant.role,
    applicant.teacherQualificationStatus,
    applicant.accountStatus,
  );
  applicant.revision += 1;
  applicant.updatedAt = now();
  return ok(200, {
    application: applicationView(state.accounts, application),
    account: applicant,
  });
}

const routes = [
  ["GET", /^\/account\/entry-context$/, entryContext],
  ["POST", /^\/account\/email-verifications$/, requestPasswordReset],
  ["POST", /^\/account\/password-resets$/, resetPassword],
  ["POST", /^\/account\/session$/, signIn],
  ["GET", /^\/account\/session$/, currentSession],
  ["DELETE", /^\/account\/session$/, signOut],
  ["GET", /^\/account\/profile$/, ownProfile],
  ["GET", /^\/account\/profile\/avatar$/, ownAvatarUrl],
  ["GET", /^\/admin\/accounts$/, listAccounts],
  ["GET", /^\/admin\/accounts\/teachers$/, listTeacherInvitations],
  ["POST", /^\/admin\/accounts\/teachers$/, inviteTeacher],
  ["POST", /^\/admin\/accounts\/teachers\/([0-9a-f-]+)\/cancel$/, cancelTeacherInvitation],
  ["GET", /^\/admin\/accounts\/([0-9a-f-]+)$/, accountDetail],
  ["GET", /^\/admin\/accounts\/([0-9a-f-]+)\/avatar$/, accountAvatarUrl],
  ["POST", /^\/admin\/accounts\/([0-9a-f-]+)\/(enable|disable)$/, changeStatus],
  ["GET", /^\/admin\/teacher-applications$/, listApplications],
  ["GET", /^\/admin\/teacher-applications\/([0-9a-f-]+)$/, applicationDetail],
  ["POST", /^\/admin\/teacher-applications\/([0-9a-f-]+)\/(approve|reject)$/, decide],
  ["GET", /^\/admin\/llm-calls\/summary$/, modelUsageSummary],
  ["GET", /^\/admin\/llm-calls$/, listModelCalls],
  ["GET", /^\/admin\/statistics$/, readLearningStatistics],
  ["GET", /^\/admin\/statistics\/feedback$/, readFeedbackStatistics],
  ["GET", /^\/admin\/statistics\/objects$/, readObjectStatistics],
  ["GET", /^\/courses$/, courseCatalog],
  ["GET", /^\/courses\/([0-9a-f-]+)$/, courseDetail],
  ["GET", /^\/materials\/management$/, materialCatalog],
  ["GET", /^\/materials\/([0-9a-f-]+)\/management$/, materialDetail],
  ["GET", /^\/feedback-inbox$/, listFeedbackInbox],
  ["GET", /^\/feedbacks\/([0-9a-f-]+)$/, feedbackDetail],
  ["POST", /^\/feedbacks\/([0-9a-f-]+)\/acceptance$/, acceptFeedback],
  ["GET", /^\/feedbacks\/([0-9a-f-]+)\/assignment-candidates$/, assignmentCandidates],
  ["POST", /^\/feedbacks\/([0-9a-f-]+)\/assignment$/, assignFeedback],
  ["POST", /^\/feedbacks\/([0-9a-f-]+)\/conclusions$/, concludeFeedback],
  ["GET", /^\/notifications$/, listNotifications],
  ["GET", /^\/notifications\/unread-count$/, unreadCount],
  ["POST", /^\/notifications\/([0-9a-f-]+)\/read$/, markRead],
  ["GET", /^\/maintenance-items$/, listMaintenance],
  ["GET", /^\/maintenance-items\/([0-9a-f-]+)$/, maintenanceDetail],
  ["POST", /^\/maintenance-items\/([0-9a-f-]+)\/actions$/, maintainerAction],
  ["GET", /^\/maintenance-items\/([0-9a-f-]+)\/history$/, maintenanceHistory],
];

function dispatch(state, request) {
  const isManagementRoute =
    request.path.startsWith("/admin/") ||
    request.path.startsWith("/feedback") ||
    request.path.startsWith("/maintenance");
  // Only a management request may consume an injected management failure; the session probe that
  // guards the page must not clear it before the page's own request arrives.
  const injected = isManagementRoute ? takeFailure(state, "admin") : undefined;
  if (injected) return injectedResponse(injected);
  for (const [method, pattern, handler] of routes) {
    if (method !== request.method) continue;
    const match = pattern.exec(request.path);
    if (match) return handler(state, request, match.slice(1));
  }
  return failure(404, "NOT_FOUND", "未实现的测试端点。");
}

/**
 * The server closure. Tests drive it directly for setup (a signed-in session, a bumped revision)
 * and through the API for the behaviour under test.
 */
export function createAdminServer() {
  const accounts = seedAccounts();
  const admin = accounts.find((account) => account.role === "ADMIN");
  const maintenance = seedMaintenance(accounts, admin);
  const state = {
    accounts,
    applications: seedApplications(),
    invitations: seedInvitations(),
    modelCalls: seedModelCalls(),
    feedback: seedFeedback(accounts),
    notifications: seedNotifications(),
    notificationRequests: [],
    notificationReadCalls: [],
    maintenance: maintenance.items,
    maintenanceEvents: maintenance.events,
    maintenanceListRequests: [],
    maintenanceActionCalls: [],
    // Each statistics read appends its filters, so a spec can assert what the page requested.
    statisticsRequests: [],
    session: null,
    issuedAt: null,
    failure: undefined,
    signInCount: 1,
  };

  return {
    state,
    accountIds: ACCOUNT_IDS,
    modelCallIds: MODEL_CALL_IDS,
    feedbackIds: FEEDBACK_IDS,
    notificationIds: NOTIFICATION_IDS,
    transferIds: TRANSFER_IDS,
    maintenanceIds: MAINTENANCE_IDS,
    statisticsObjectIds: STATISTICS_OBJECT_IDS,
    /** Signs a seeded account in on the server without going through the form. */
    signInAs(role) {
      const account = state.accounts.find(
        (row) => row.role === role && row.accountStatus === "ENABLED",
      );
      state.session = { accountId: account.accountId };
      state.issuedAt = nextIssuedAt(state);
      return account;
    },
    signedOutOnServer() {
      state.session = null;
      state.issuedAt = null;
    },
    failOnce(scope, injected) {
      state.failure = { scope, ...injected };
    },
    /** Simulates another administrator changing the row while this page is open. */
    bumpAccountRevision(accountId) {
      const account = accountById(state, accountId);
      account.revision += 1;
      return account.revision;
    },
    bumpApplicationRevision(applicationId) {
      const application = state.applications.find((row) => row.applicationId === applicationId);
      application.revision += 1;
      return application.revision;
    },
    bumpFeedbackRevision(feedbackId) {
      const entry = feedbackById(state.feedback, feedbackId);
      entry.revision += 1;
      return entry.revision;
    },
    removeFeedback(feedbackId) {
      state.feedback = state.feedback.filter((entry) => entry.feedbackId !== feedbackId);
    },
    currentIssuedAt() {
      return state.issuedAt;
    },
    handle(request) {
      return dispatch(state, request);
    },
  };
}
