import type { components } from "@project2/contracts";

type Schema = components["schemas"];

const accountId = "76d32f83-17b1-41fa-9d57-c29bb92ce101";
const applicationId = "76d32f83-17b1-41fa-9d57-c29bb92ce102";
const verificationId = "76d32f83-17b1-41fa-9d57-c29bb92ce103";
const expiresAt = "2030-01-01T10:10:00Z";
const createdAt = "2030-01-01T10:00:00Z";
const account = {
  accountId,
  email: "learner@example.test",
  displayName: "示例学生",
  role: "STUDENT",
  teacherQualificationStatus: "NONE",
  accountStatus: "ENABLED",
  accessLevel: "STUDENT",
  revision: 1,
  createdAt,
} satisfies Schema["AccountSummary"];
const profile = {
  accountId,
  email: account.email,
  displayName: account.displayName,
  emailVerifiedAt: createdAt,
  hasAvatar: false,
  revision: 1,
} satisfies Schema["AccountProfile"];
const quotaWindow = {
  limit: 10,
  settledCost: 3,
  remainingCost: 6,
  windowStartedAt: "2026-12-11T01:00:00Z",
  windowEndsAt: "2026-12-18T01:00:00Z",
  quotaWindowState: "ACTIVE",
} satisfies Schema["QuotaWindow"];
const llmQuota = {
  accountId,
  quotaMode: "STUDENT_OR_TEACHER",
  costUnit: "CREDIT",
  sevenDay: quotaWindow,
  fiveHour: {
    ...quotaWindow,
    limit: 5,
    settledCost: 5,
    remainingCost: 0,
    quotaWindowState: "EXHAUSTED",
  },
} satisfies Schema["MyLlmQuotaView"];
const application = {
  applicationId,
  applicationStatus: "PENDING",
  statement: "承担本学期的教学工作",
  submittedAt: createdAt,
  revision: 1,
} satisfies Schema["MyTeacherApplicationView"];
const adminApplication = {
  ...application,
  source: "SELF_APPLIED",
  applicant: {
    accountId,
    email: account.email,
    displayName: account.displayName,
    hasAvatar: false,
  },
} satisfies Schema["AdminTeacherApplicationView"];
const adminAccount = {
  quotaSummary: {
    quotaMode: "STUDENT_OR_TEACHER",
    quotaState: "FIVE_HOUR_EXHAUSTED",
    policyRevision: 1,
    globalResetEpoch: 1,
    accountResetEpoch: 1,
    lastConsumedAt: createdAt,
    sevenDay: { ...quotaWindow, reservedCost: 1 },
    fiveHour: { ...llmQuota.fiveHour, reservedCost: 0 },
  },
  ...account,
  hasAvatar: false,
  updatedAt: createdAt,
} satisfies Schema["AdminAccountView"];
const decidedAccount = {
  ...adminAccount,
  revision: 2,
  role: "TEACHER",
  teacherQualificationStatus: "APPROVED",
  accessLevel: "TEACHER",
} satisfies Schema["AdminAccountView"];
const decidedBy = {
  accountId: "76d32f83-17b1-41fa-9d57-c29bb92ce110",
  displayName: "示例管理员",
  role: "ADMIN",
} satisfies NonNullable<Schema["AdminTeacherApplicationView"]["decidedBy"]>;

// Synthetic requests for the two invitation activation entry points.
export const invitationActivationFixtures = {
  teacher: {
    token: "t".repeat(43),
    inviteRole: "TEACHER",
    displayName: "示例教师",
    password: "synthetic-password",
  },
  admin: {
    token: "a".repeat(43),
    inviteRole: "ADMIN",
    displayName: "示例管理员",
    password: "synthetic-password",
  },
} satisfies Record<"teacher" | "admin", Schema["ActivateInvitationRequest"]>;

// Synthetic response samples. These are for tests and contract examples, not runtime data.
export const accountLifecycleFixtures = {
  registered: account,
  profile,
  llmQuota,
  profileEtag: '"1"',
  pendingApplication: application,
  myApplications: {
    items: [application],
    page: 1,
    size: 20,
    total: 1,
  } satisfies Schema["MyTeacherApplicationViewPage"],
  adminApplications: {
    items: [adminApplication],
    page: 1,
    size: 20,
    total: 1,
  } satisfies Schema["AdminTeacherApplicationViewPage"],
  approved: {
    application: {
      ...adminApplication,
      revision: 2,
      applicationStatus: "APPROVED",
      decidedAt: createdAt,
      decidedBy,
    },
    account: decidedAccount,
  } satisfies Schema["TeacherDecisionResult"],
  rejected: {
    application: {
      ...adminApplication,
      revision: 2,
      applicationStatus: "REJECTED",
      decidedAt: createdAt,
      decidedBy,
      rejectionReason: "请补充任教情况",
    },
    account: { ...adminAccount, revision: 2, teacherQualificationStatus: "REJECTED" },
  } satisfies Schema["TeacherDecisionResult"],
  adminAccounts: {
    items: [adminAccount],
    page: 1,
    size: 20,
    total: 1,
  } satisfies Schema["AdminAccountViewPage"],
  disabledAccount: {
    ...adminAccount,
    revision: 2,
    accountStatus: "DISABLED",
    accessLevel: "DISABLED",
  } satisfies Schema["AdminAccountView"],
  teacherInvitation: {
    invitationId: "76d32f83-17b1-41fa-9d57-c29bb92ce104",
    email: "teacher.new@example.test",
    invitationStatus: "PENDING",
    cancellable: true,
    createdAt,
    expiresAt,
  } satisfies Schema["TeacherInvitation"],
  activatedTeacher: {
    ...account,
    role: "TEACHER",
    teacherQualificationStatus: "APPROVED",
    accessLevel: "TEACHER",
  } satisfies Schema["AccountSummary"],
  activationCooldown: { resendAfterSeconds: 60 } satisfies Schema["VerificationCooldown"],
  resetVerification: {
    purpose: "PASSWORD_RESET",
    requests: [{ verificationId, expiresAt }],
    resendAfterSeconds: 60,
  } satisfies Schema["PasswordResetVerification"],
  emailVerification: {
    purpose: "EMAIL_CHANGE",
    requests: [
      { verificationId, expiresAt, side: "OLD" },
      { verificationId: "76d32f83-17b1-41fa-9d57-c29bb92ce105", expiresAt, side: "NEW" },
    ],
    resendAfterSeconds: 60,
  } satisfies Schema["EmailChangeVerification"],
  changedEmail: { accountId, email: "changed@example.test" } satisfies Schema["ChangedEmail"],
  avatarUpload: {
    uploadId: "76d32f83-17b1-41fa-9d57-c29bb92ce106",
    putUrl: "https://storage.example.test/synthetic-upload",
    requiredHeaders: { "Content-Type": "image/png" },
    expiresAt,
  } satisfies Schema["AvatarUploadTicket"],
  avatarReceipt: {
    uploadReceiptId: "76d32f83-17b1-41fa-9d57-c29bb92ce107",
  } satisfies Schema["AvatarUploadReceipt"],
  avatar: {
    url: "https://storage.example.test/synthetic-avatar",
    expiresAt,
  } satisfies Schema["AvatarUrl"],
  invalidCode: {
    code: "EMAIL_VERIFICATION_INVALID",
    message: "验证码不可使用。",
  } satisfies Schema["ApiError"],
  revisionConflict: {
    code: "REVISION_CONFLICT",
    message: "状态已变化，请刷新后重试。",
    details: { revision: 2 },
  } satisfies Schema["ApiError"],
};
