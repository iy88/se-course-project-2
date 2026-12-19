import axios, { AxiosHeaders, type AxiosError } from "axios";
import type { components } from "@project2/contracts";
import { notificationMethods } from "@project2/api-client/notifications";

export type { components, paths } from "@project2/contracts";
export {
  courseDetailRoute,
  courseHref,
  courseSectionRoute,
  parseCourseReadingPath,
  sectionReferenceHref,
} from "@project2/contracts/course-navigation";
export { adminFeaturePaths } from "@project2/contracts/admin-feature-paths";
export {
  parseQaPath,
  parseQaRouteSearch,
  qaAttachmentOpenHref,
  qaCitationOpenHref,
  qaCreateSessionRequest,
  qaEntryHref,
  qaHref,
  qaRoute,
  qaSessionHref,
  qaSessionRoute,
} from "@project2/contracts/qa-navigation";
export type { QaPathSelection, QaRouteSearch } from "@project2/contracts/qa-navigation";
export type {
  AnswerFeedbackActionProps,
  AnswerFeedbackTargetType,
  AttachmentCardProps,
  AttachmentPickerProps,
  CitationMarkProps,
  CitationPanelProps,
  MessageRendererProps,
  QaActiveGeneration,
  QaAssistantMessage,
  QaAssistantStatus,
  QaAttachmentUploadRequest,
  QaAttachmentUploadTicket,
  QaAttachmentView,
  QaCitationView,
  QaComponents,
  QaContextUsage,
  QaCountKind,
  QaCreateSessionRequest,
  QaGenerationAccepted,
  QaGenerationRequest,
  QaGenerationSync,
  QaLocatorView,
  QaMessage,
  QaOrigin,
  QaOriginType,
  QaPartKind,
  QaPartView,
  QaQueryTokenUsage,
  QaQuotaView,
  QaReadOnlyEvidence,
  QaSessionListItem,
  QaSessionPage,
  QaSessionSnapshot,
  QaSiblingNavigation,
  QaSseDeltaData,
  QaSseEvent,
  QaSseSourcesData,
  QaSseQueryUsageUpdatedData,
  QaTitleSnapshots,
  QaUsageFieldStatus,
  QaUserMessage,
  QuotaIndicatorProps,
} from "@project2/contracts/qa-composition";
export type {
  MarkdownDisplayProps,
  MaterialReference,
} from "@project2/contracts/course-composition";
type ErrorBody = components["schemas"]["ApiError"];

export type FeedbackDispute = components["schemas"]["FeedbackDispute"];
export type FeedbackDetail = components["schemas"]["FeedbackDetail"];

export class ApiError extends Error {
  readonly code: string;
  readonly status?: number;
  readonly details?: ErrorBody["details"];
  readonly traceId?: string;
  readonly retryAfterSeconds?: number;

  constructor(
    code: string,
    message: string,
    status?: number,
    details?: ErrorBody["details"],
    traceId?: string,
    retryAfterSeconds?: number,
  ) {
    super(message);
    this.name = "ApiError";
    this.code = code;
    this.status = status;
    this.details = details;
    this.traceId = traceId;
    this.retryAfterSeconds = retryAfterSeconds;
  }
}

export type Options = {
  method?: "GET" | "HEAD" | "OPTIONS" | "POST" | "PUT" | "PATCH" | "DELETE";
  query?: object;
  body?: unknown;
  csrf?: { entryToken: string } | "origin-only";
  signal?: AbortSignal;
  handleUnauthorized?: boolean;
  timeout?: number;
  headers?: {
    "Idempotency-Key"?: string;
    "If-Match"?: string;
    "X-Course-Index-Version"?: string;
  };
};

const prefix = "/api/v1";
const csrfHeader = "X-CSRF-Token";

function validatePath(path: string) {
  const target = new URL(prefix + path, "https://project2.invalid");
  if (
    !path.startsWith("/") ||
    path.startsWith("//") ||
    target.origin !== "https://project2.invalid" ||
    !target.pathname.startsWith(prefix + "/") ||
    /[\\\s?#]/u.test(path)
  ) {
    throw new TypeError("Expected an API-relative path.");
  }
}

function parseRetryAfter(value: unknown): number | undefined {
  if (typeof value !== "string" && typeof value !== "number") return undefined;
  const digits = String(value).trim();
  if (!/^[0-9]+$/u.test(digits)) return undefined;
  const seconds = Number(digits);
  return Number.isSafeInteger(seconds) && seconds > 0 ? seconds : undefined;
}

function apiError(error: AxiosError<unknown>) {
  const status = error.response?.status;
  const body = error.response?.data;
  const data = typeof body === "object" && body !== null ? (body as Partial<ErrorBody>) : {};
  const headers = error.response?.headers;
  const header = (name: string): unknown =>
    headers instanceof AxiosHeaders
      ? headers.get(name)
      : Object.entries(headers ?? {}).find(([key]) => key.toLowerCase() === name)?.[1];
  const traceId = header("x-request-id");
  return new ApiError(
    typeof data.code === "string" ? data.code : status ? "HTTP_ERROR" : "NETWORK_ERROR",
    typeof data.message === "string" ? data.message : "请求失败，请重试。",
    status,
    data.details,
    typeof data.traceId === "string"
      ? data.traceId
      : typeof traceId === "string"
        ? traceId
        : undefined,
    status === 429 ? parseRetryAfter(header("retry-after")) : undefined,
  );
}

export function createApiClient(onUnauthorized?: () => void) {
  const http = axios.create({
    baseURL: prefix,
    allowAbsoluteUrls: false,
    withCredentials: true,
    xsrfCookieName: "__Host-p2_csrf",
    xsrfHeaderName: csrfHeader,
    timeout: 10_000,
    // Spring binds repeated query parameters, not a bracketed array name.
    paramsSerializer: { indexes: null },
  });

  async function request<T>(path: string, options: Options = {}): Promise<T> {
    validatePath(path);

    const method = options.method ?? "GET";
    const write = !["GET", "HEAD", "OPTIONS"].includes(method);
    const entry = write && typeof options.csrf === "object" ? options.csrf.entryToken : undefined;
    try {
      const response = await http.request<T>({
        url: path,
        method,
        params: options.query,
        data: options.body,
        signal: options.signal,
        timeout: options.timeout ?? 10_000,
        withXSRFToken: write && options.csrf === undefined,
        headers: { ...options.headers, ...(entry === undefined ? {} : { [csrfHeader]: entry }) },
      });
      return response.data;
    } catch (error) {
      if (!axios.isAxiosError<unknown>(error) || axios.isCancel(error)) {
        throw error;
      }
      if (error.response?.status === 401 && options.handleUnauthorized !== false) {
        onUnauthorized?.();
      }
      throw apiError(error);
    }
  }

  return {
    request,
    adminAccounts: adminAccountMethods(request),
    courses: courseMethods(request),
    notifications: notificationMethods(request),
    account: {
      ...accountLifecycleMethods(request),
      entryContext: () => request<components["schemas"]["EntryContext"]>("/account/entry-context"),
      session: () =>
        request<components["schemas"]["IdentityView"]>("/account/session", {
          handleUnauthorized: false,
        }),
      signIn: (body: components["schemas"]["SignInRequest"], entryToken: string) =>
        request<components["schemas"]["IdentityView"]>("/account/session", {
          method: "POST",
          body,
          csrf: { entryToken },
          handleUnauthorized: false,
        }),
      signOut: () => request<void>("/account/session", { method: "DELETE", csrf: "origin-only" }),
    },
  };
}

type AccountRequest = <T>(path: string, options?: Options) => Promise<T>;
type Schemas = components["schemas"];
export type CourseFilterQuery = { categoryId?: string; tagIds?: readonly string[] };
export type KeywordCourseSearchQuery = CourseFilterQuery & {
  keyword: string;
  page?: number;
  size?: number;
};
export type PublicCourseDirectoryQuery = CourseFilterQuery & { cursor?: string; limit?: number };
export type CourseDirectoryQuery = CourseFilterQuery & { page?: number; size?: number };
export type CourseSearchPage<T> = {
  items: T[];
  page: number;
  size: number;
  total: number;
  hasNext: boolean;
  /** Present for keyword pages; a directory envelope has no index version. */
  indexVersion?: string;
  pageResetReason?: Schemas["CoursePageResetReason"];
};
/** A keyword response always carries the version its ranking was built from. */
export type KeywordCourseSearchPage<T> = CourseSearchPage<T> & { indexVersion: string };
export type PublicCourseDirectoryPage = {
  items: Schemas["PublicCourse"][];
  nextCursor?: string;
};
export type CourseDirectoryPage = Omit<
  CourseSearchPage<Schemas["CourseSearchResult"]>,
  "indexVersion" | "pageResetReason"
>;
type RequestOptions = { signal?: AbortSignal; indexVersion?: string };
type PageQuery = { page?: number; size?: number; sort?: string };
type AccountListQuery = PageQuery & {
  query?: string;
  role?: Schemas["AccountRole"];
  teacherQualificationStatus?: Schemas["TeacherQualificationStatus"];
  accountStatus?: Schemas["AccountStatus"];
};
type ApplicationListQuery = PageQuery & { applicationStatus?: Schemas["TeacherApplicationStatus"] };
type TeacherInvitationListQuery = PageQuery & {
  invitationStatus?: Schemas["TeacherInvitationStatus"];
};

function entryWrite(body: unknown, token: string, idempotencyKey?: string): Options {
  return {
    body,
    method: "POST",
    csrf: { entryToken: token },
    ...(idempotencyKey === undefined ? {} : { headers: { "Idempotency-Key": idempotencyKey } }),
    handleUnauthorized: false,
  };
}

function segment(id: string): string {
  if (!/^[a-f0-9]{8}(?:-[a-f0-9]{4}){3}-[a-f0-9]{12}$/iu.test(id)) {
    throw new TypeError("Expected a UUID resource identifier.");
  }
  return encodeURIComponent(id);
}

/** The server trims and collapses whitespace without changing letter case. */
export function normalizeCourseKeyword(keyword: string): string {
  return keyword.trim().replace(/\s+/gu, " ");
}

/** Course tag filters are unordered and repeated IDs have one meaning. */
export function normalizeCourseTagIds(tagIds: readonly string[]): string[] {
  return [...new Set(tagIds)].sort();
}

function courseFilterParams(query: CourseFilterQuery) {
  return {
    ...(query.categoryId === undefined ? {} : { categoryId: segment(query.categoryId) }),
    ...(query.tagIds === undefined
      ? {}
      : { tagIds: normalizeCourseTagIds(query.tagIds).map(segment) }),
  };
}

function keywordParam(keyword: string): string {
  const normalized = normalizeCourseKeyword(keyword);
  if (normalized.length === 0) throw new TypeError("Expected a non-empty course keyword.");
  return normalized;
}

/** `undefined` keeps a first search free of the paging header; the value itself is opaque. */
function indexVersionHeader(indexVersion: string | undefined) {
  if (indexVersion === undefined) return undefined;
  if (indexVersion.length === 0 || /[\r\n]/u.test(indexVersion)) {
    throw new TypeError("Expected a non-empty single-line index version.");
  }
  return { "X-Course-Index-Version": indexVersion };
}

function isKeywordQuery(
  query: KeywordCourseSearchQuery | PublicCourseDirectoryQuery | CourseDirectoryQuery,
): query is KeywordCourseSearchQuery {
  return "keyword" in query;
}

function revisionTag(revision: number): string {
  if (!Number.isSafeInteger(revision) || revision < 1) throw new TypeError("Invalid revision.");
  return `"${revision}"`;
}

function accountLifecycleMethods(request: AccountRequest) {
  return {
    register: (body: Schemas["RegisterAccountRequest"], token: string) =>
      request<Schemas["AccountSummary"]>("/accounts", entryWrite(body, token)),
    activateInvitation: (body: Schemas["ActivateInvitationRequest"], entryCsrfToken: string) =>
      request<Schemas["AccountSummary"]>(
        "/account/invitations/activate",
        entryWrite(body, entryCsrfToken),
      ),
    inspectInvitation: (body: Schemas["InvitationStatusRequest"], entryCsrfToken: string) =>
      request<Schemas["InvitationStatusResponse"]>(
        "/account/invitations/status",
        entryWrite(body, entryCsrfToken),
      ),
    resendInvitation: (body: Schemas["InvitationResendRequest"], entryCsrfToken: string) =>
      request<Schemas["InvitationResendResponse"]>(
        "/account/invitations/resend",
        entryWrite(body, entryCsrfToken),
      ),
    requestEntryCode: (body: Schemas["EntryVerificationRequest"], token: string) =>
      request<Schemas["VerificationCooldown"]>(
        "/account/email-verifications",
        entryWrite(body, token),
      ),
    requestPasswordResetCode: (
      body: Schemas["PasswordResetVerificationRequest"],
      token: string,
      key: string,
    ) =>
      request<Schemas["PasswordResetVerification"]>(
        "/account/email-verifications",
        entryWrite(body, token, key),
      ),
    requestEmailChangeCodes: (body: Schemas["EmailChangeVerificationRequest"], key: string) =>
      request<Schemas["EmailChangeVerification"]>("/account/email-verifications", {
        method: "POST",
        body,
        headers: { "Idempotency-Key": key },
      }),
    changePassword: (body: Schemas["ChangePasswordRequest"]) =>
      request<void>("/account/password", { method: "PUT", body }),
    resetPassword: (body: Schemas["ResetPasswordRequest"], token: string, key: string) =>
      request<void>("/account/password-resets", entryWrite(body, token, key)),
    changeEmail: (body: Schemas["ChangeEmailRequest"], key: string) =>
      request<Schemas["ChangedEmail"]>("/account/email", {
        method: "PUT",
        body,
        headers: { "Idempotency-Key": key },
      }),
    submitTeacherApplication: (body: Schemas["TeacherApplicationRequest"]) =>
      request<Schemas["MyTeacherApplicationView"]>("/account/teacher-applications", {
        method: "POST",
        body,
      }),
    listTeacherApplications: (query?: PageQuery) =>
      request<Schemas["MyTeacherApplicationViewPage"]>("/account/teacher-applications", { query }),
    llmQuota: () => request<Schemas["MyLlmQuotaView"]>("/account/llm-quota"),
    profile: () => request<Schemas["AccountProfile"]>("/account/profile"),
    updateProfile: (body: Schemas["ChangeProfileRequest"]) =>
      request<Schemas["AccountProfile"]>("/account/profile", { method: "PATCH", body }),
    setAvatar: (body: Schemas["SetAvatarRequest"]) =>
      request<Schemas["AccountProfile"]>("/account/profile/avatar", { method: "PUT", body }),
    deleteAvatar: (revision: number) =>
      request<void>("/account/profile/avatar", {
        method: "DELETE",
        headers: { "If-Match": revisionTag(revision) },
      }),
    avatarUrl: () => request<Schemas["AvatarUrl"]>("/account/profile/avatar"),
    beginAvatarUpload: (body: Schemas["AvatarUploadRequest"]) =>
      request<Schemas["AvatarUploadTicket"]>("/account/profile/avatar-uploads", {
        method: "POST",
        body,
      }),
    confirmAvatarUpload: (uploadId: string) =>
      request<Schemas["AvatarUploadReceipt"]>(
        `/account/profile/avatar-uploads/${segment(uploadId)}/confirm`,
        { method: "POST" },
      ),
  };
}

function adminAccountMethods(request: AccountRequest) {
  const accounts = "/admin/accounts";
  const applications = "/admin/teacher-applications";
  return {
    list: (query?: AccountListQuery) =>
      request<Schemas["AdminAccountViewPage"]>(accounts, { query }),
    detail: (id: string) => request<Schemas["AdminAccountView"]>(`${accounts}/${segment(id)}`),
    avatarUrl: (id: string) => request<Schemas["AvatarUrl"]>(`${accounts}/${segment(id)}/avatar`),
    enable: (id: string, body: Schemas["ChangeAccountStatusRequest"]) =>
      request<Schemas["AdminAccountView"]>(`${accounts}/${segment(id)}/enable`, {
        method: "POST",
        body,
      }),
    disable: (id: string, body: Schemas["ChangeAccountStatusRequest"]) =>
      request<Schemas["AdminAccountView"]>(`${accounts}/${segment(id)}/disable`, {
        method: "POST",
        body,
      }),
    inviteTeacher: (body: Schemas["InviteTeacherRequest"]) =>
      request<Schemas["TeacherInvitation"]>(`${accounts}/teachers`, { method: "POST", body }),
    listTeacherInvitations: (query?: TeacherInvitationListQuery) =>
      request<Schemas["TeacherInvitationViewPage"]>(`${accounts}/teachers`, { query }),
    cancelTeacherInvitation: (id: string) =>
      request<Schemas["TeacherInvitation"]>(`${accounts}/teachers/${segment(id)}/cancel`, {
        method: "POST",
      }),
    listApplications: (query?: ApplicationListQuery) =>
      request<Schemas["AdminTeacherApplicationViewPage"]>(applications, { query }),
    applicationDetail: (id: string) =>
      request<Schemas["AdminTeacherApplicationView"]>(`${applications}/${segment(id)}`),
    approveApplication: (id: string, body: Schemas["ApproveTeacherApplication"]) =>
      request<Schemas["TeacherDecisionResult"]>(`${applications}/${segment(id)}/approve`, {
        method: "POST",
        body,
      }),
    rejectApplication: (id: string, body: Schemas["RejectTeacherApplication"]) =>
      request<Schemas["TeacherDecisionResult"]>(`${applications}/${segment(id)}/reject`, {
        method: "POST",
        body,
      }),
  };
}

function courseMethods(request: AccountRequest) {
  return {
    categories: () => request<{ items: Schemas["CourseCategory"][] }>("/public/course-categories"),
    tags: (query: { categoryId?: string; cursor?: string; limit?: number }) =>
      request<Schemas["PublicCourseTagPage"]>("/public/course-tags", {
        query: {
          ...query,
          categoryId: query.categoryId === undefined ? undefined : segment(query.categoryId),
        },
      }),
    discovery: (categoryId: string, limit: number) =>
      request<{ items: Schemas["CourseDiscoveryItem"][] }>("/public/course-discovery", {
        query: { categoryId: segment(categoryId), limit },
      }),
    searchPublic: publicCourseSearch(request),
    search: sessionCourseSearch(request),
  };
}

/**
 * TanStack Query can abort a superseded mount signal in the same tick. Deferring one
 * microtask keeps a synchronously cancelled search from reaching the network.
 */
function requestUnlessAborted<T>(
  signal: AbortSignal | undefined,
  send: () => Promise<T>,
): Promise<T> {
  if (signal === undefined) return send();
  return Promise.resolve().then(() => {
    signal.throwIfAborted();
    return send();
  });
}

// Allow the server's 24-second ranking deadline plus network overhead.
const KEYWORD_SEARCH_TIMEOUT_MS = 28_000;

function publicCourseSearch(request: AccountRequest) {
  function searchPublic(
    query: KeywordCourseSearchQuery,
    options?: RequestOptions,
  ): Promise<KeywordCourseSearchPage<Schemas["PublicCourse"]>>;
  function searchPublic(
    query: PublicCourseDirectoryQuery,
    options?: RequestOptions,
  ): Promise<PublicCourseDirectoryPage>;
  function searchPublic(
    query: KeywordCourseSearchQuery | PublicCourseDirectoryQuery,
    options?: RequestOptions,
  ): Promise<KeywordCourseSearchPage<Schemas["PublicCourse"]> | PublicCourseDirectoryPage> {
    const filters = courseFilterParams(query);
    if (isKeywordQuery(query)) {
      const params = {
        ...filters,
        keyword: keywordParam(query.keyword),
        page: query.page,
        size: query.size,
      };
      const headers = indexVersionHeader(options?.indexVersion);
      return requestUnlessAborted(options?.signal, () =>
        request<KeywordCourseSearchPage<Schemas["PublicCourse"]>>("/public/courses", {
          query: params,
          timeout: KEYWORD_SEARCH_TIMEOUT_MS,
          signal: options?.signal,
          ...(headers === undefined ? {} : { headers }),
        }),
      );
    }
    return requestUnlessAborted(options?.signal, () =>
      request<PublicCourseDirectoryPage>("/public/courses", {
        query: { ...filters, cursor: query.cursor, limit: query.limit },
        signal: options?.signal,
      }),
    );
  }
  return searchPublic;
}

function sessionCourseSearch(request: AccountRequest) {
  function search(
    query: KeywordCourseSearchQuery,
    options?: RequestOptions,
  ): Promise<KeywordCourseSearchPage<Schemas["CourseSearchResult"]>>;
  function search(
    query: CourseDirectoryQuery,
    options?: RequestOptions,
  ): Promise<CourseDirectoryPage>;
  function search(
    query: KeywordCourseSearchQuery | CourseDirectoryQuery,
    options?: RequestOptions,
  ): Promise<KeywordCourseSearchPage<Schemas["CourseSearchResult"]> | CourseDirectoryPage> {
    const filters = courseFilterParams(query);
    if (isKeywordQuery(query)) {
      const params = {
        ...filters,
        keyword: keywordParam(query.keyword),
        page: query.page,
        size: query.size,
      };
      const headers = indexVersionHeader(options?.indexVersion);
      return requestUnlessAborted(options?.signal, () =>
        request<KeywordCourseSearchPage<Schemas["CourseSearchResult"]>>("/courses", {
          query: params,
          timeout: KEYWORD_SEARCH_TIMEOUT_MS,
          signal: options?.signal,
          ...(headers === undefined ? {} : { headers }),
        }),
      );
    }
    return requestUnlessAborted(options?.signal, () =>
      request<CourseDirectoryPage>("/courses", {
        query: { ...filters, page: query.page, size: query.size },
        signal: options?.signal,
      }),
    );
  }
  return search;
}
