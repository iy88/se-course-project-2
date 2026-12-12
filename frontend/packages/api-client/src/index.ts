import axios, { AxiosHeaders, type AxiosError } from "axios";
import type { components } from "@project2/contracts";

export type { components, paths } from "@project2/contracts";
export {
  courseDetailRoute,
  courseHref,
  courseSectionRoute,
  parseCourseReadingPath,
  sectionReferenceHref,
} from "@project2/contracts/course-navigation";
export { adminFeaturePaths } from "@project2/contracts/admin-feature-paths";
type ErrorBody = components["schemas"]["ApiError"];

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

type Options = {
  method?: "GET" | "HEAD" | "OPTIONS" | "POST" | "PUT" | "PATCH" | "DELETE";
  query?: object;
  body?: unknown;
  csrf?: { entryToken: string } | "origin-only";
  signal?: AbortSignal;
  handleUnauthorized?: boolean;
  headers?: { "Idempotency-Key"?: string; "If-Match"?: string };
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
    searchPublic: (query: {
      categoryId?: string;
      tagIds?: readonly string[];
      keyword?: string;
      cursor?: string;
      limit?: number;
    }) =>
      request<{ items: Schemas["PublicCourse"][]; nextCursor?: string }>("/public/courses", {
        query: {
          ...query,
          categoryId: query.categoryId === undefined ? undefined : segment(query.categoryId),
          tagIds: query.tagIds?.map(segment),
        },
      }),
    search: (query: {
      categoryId?: string;
      tagIds?: readonly string[];
      keyword?: string;
      page?: number;
      size?: number;
    }) =>
      request<{
        items: Schemas["CourseSearchResult"][];
        page: number;
        size: number;
        total: number;
        hasNext: boolean;
      }>("/courses", {
        query: {
          ...query,
          categoryId: query.categoryId === undefined ? undefined : segment(query.categoryId),
          tagIds: query.tagIds?.map(segment),
        },
      }),
  };
}
