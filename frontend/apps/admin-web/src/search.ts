import { isDraftTab, type DraftTab } from "@project2/course-editor/tabs";
import type { components } from "@project2/api-client";

type AccountRole = components["schemas"]["AccountRole"];
type AccountStatus = components["schemas"]["AccountStatus"];
type TeacherQualificationStatus = components["schemas"]["TeacherQualificationStatus"];
type ApplicationStatus = components["schemas"]["TeacherApplicationStatus"];
type TeacherInvitationStatus = components["schemas"]["TeacherInvitationStatus"];

import { quotaStates, type QuotaState } from "./features/quota/api";

export const accountSorts = [
  "createdAt,desc",
  "createdAt,asc",
  "displayName,asc",
  "displayName,desc",
  "lastActivityAt,asc",
  "lastActivityAt,desc",
  "sevenDayUsed,asc",
  "sevenDayUsed,desc",
  "fiveHourUsed,asc",
  "fiveHourUsed,desc",
] as const;
export const applicationSorts = ["submittedAt,asc", "submittedAt,desc"] as const;
export const pageSizes = [10, 20, 50] as const;

export type AccountSearch = {
  page: number;
  size: number;
  sort?: (typeof accountSorts)[number];
  query?: string;
  role?: AccountRole;
  teacherQualificationStatus?: TeacherQualificationStatus;
  accountStatus?: AccountStatus;
  quotaState?: QuotaState;
  hasActiveQuotaWindow?: "true" | "false";
};

export type ApplicationSearch = {
  page: number;
  size: number;
  sort?: (typeof applicationSorts)[number];
  applicationStatus?: ApplicationStatus;
};

export type InvitationSearch = {
  page: number;
  size: number;
  invitationStatus?: TeacherInvitationStatus;
};

const roles: readonly AccountRole[] = ["STUDENT", "TEACHER", "ADMIN"];
const accountStatuses: readonly AccountStatus[] = ["ENABLED", "DISABLED"];
const qualificationStatuses: readonly TeacherQualificationStatus[] = [
  "NONE",
  "PENDING",
  "APPROVED",
  "REJECTED",
];
const applicationStatuses: readonly ApplicationStatus[] = ["PENDING", "APPROVED", "REJECTED"];
export const invitationStatuses: readonly TeacherInvitationStatus[] = [
  "PENDING",
  "ACCEPTED",
  "CANCELLED",
  "EXPIRED",
];

function positiveInteger(value: unknown, fallback: number): number {
  const parsed = typeof value === "number" ? value : Number(value);
  return Number.isSafeInteger(parsed) && parsed > 0 ? parsed : fallback;
}

function oneOf<T extends string>(value: unknown, allowed: readonly T[]): T | undefined {
  return typeof value === "string" && (allowed as readonly string[]).includes(value)
    ? (value as T)
    : undefined;
}

function pageSize(value: unknown): number {
  const size = positiveInteger(value, 20);
  return (pageSizes as readonly number[]).includes(size) ? size : 20;
}

export function parseFeedbackSearch(search: Record<string, unknown>) {
  return {
    page: positiveInteger(search.page, 1),
    size: pageSize(search.size),
    stage: oneOf(search.stage, ["pending", "in_progress"] as const),
  };
}

function text(value: unknown): string | undefined {
  return typeof value === "string" && value.trim() !== "" ? value.trim() : undefined;
}

/** Query-string form of the account list; unknown or malformed values fall back to first page. */
export function parseAccountSearch(search: Record<string, unknown>): AccountSearch {
  return {
    page: positiveInteger(search.page, 1),
    size: Number(search.size) === 100 ? 100 : pageSize(search.size),
    sort: oneOf(search.sort, accountSorts),
    query: text(search.query),
    role: oneOf(search.role, roles),
    teacherQualificationStatus: oneOf(search.teacherQualificationStatus, qualificationStatuses),
    accountStatus: oneOf(search.accountStatus, accountStatuses),
    quotaState: oneOf(search.quotaState, quotaStates),
    hasActiveQuotaWindow: oneOf(String(search.hasActiveQuotaWindow), ["true", "false"] as const),
  };
}

/** Query-string form of the teacher application list. */
export function parseApplicationSearch(search: Record<string, unknown>): ApplicationSearch {
  return {
    page: positiveInteger(search.page, 1),
    size: pageSize(search.size),
    sort: oneOf(search.sort, applicationSorts),
    applicationStatus: oneOf(search.applicationStatus, applicationStatuses),
  };
}

/** Query-string form of the teacher invitation history. */
export function parseInvitationSearch(search: Record<string, unknown>): InvitationSearch {
  return {
    page: positiveInteger(search.page, 1),
    size: pageSize(search.size),
    invitationStatus: oneOf(search.invitationStatus, invitationStatuses),
  };
}

const uuidPattern = /^[0-9a-f]{8}-(?:[0-9a-f]{4}-){3}[0-9a-f]{12}$/iu;

export type CourseAdminSearch = {
  reviewRequestId?: string;
  view?: "all" | "taxonomy";
  keyword?: string;
  page?: number;
  size?: number;
  courseId?: string;
  draftTab?: DraftTab;
  sectionId?: string;
};

export function parseCourseAdminSearch(search: Record<string, unknown>): CourseAdminSearch {
  const { reviewRequestId, view, courseId, sectionId, keyword, draftTab } = search;
  if (typeof reviewRequestId === "string" && uuidPattern.test(reviewRequestId))
    return { reviewRequestId };
  if (view !== "all") return view === "taxonomy" ? { view } : {};
  const list: CourseAdminSearch = {
    view,
    page: positiveInteger(search.page, 1),
    size: pageSize(search.size),
    keyword: typeof keyword === "string" ? keyword.trim() || undefined : undefined,
  };
  if (typeof courseId !== "string" || !uuidPattern.test(courseId)) return list;
  if (typeof sectionId === "string" && (sectionId === "index" || uuidPattern.test(sectionId)))
    return { ...list, courseId, sectionId };
  return { ...list, courseId, draftTab: isDraftTab(draftTab) ? draftTab : undefined };
}

/** A management entry this SPA serves, together with the list filters in its address. */
export type RestoreTarget =
  | { kind: "accounts"; search: AccountSearch }
  | { kind: "material-detail"; materialId: string; search: Record<string, unknown> }
  | { kind: "account-detail"; accountId: string }
  | { kind: "applications"; search: ApplicationSearch }
  | { kind: "application-detail"; applicationId: string }
  | { kind: "invite-teacher"; search: InvitationSearch }
  | { kind: "feedback-detail"; feedbackId: string }
  | { kind: "courses"; search: ReturnType<typeof parseCourseAdminSearch> }
  | { kind: "maintenance-detail"; itemId: string; transferId?: string };

function pathOf(target: string): string {
  const index = target.indexOf("?");
  return index < 0 ? target : target.slice(0, index);
}

function queryOf(target: string): Record<string, unknown> {
  const index = target.indexOf("?");
  return index < 0 ? {} : Object.fromEntries(new URLSearchParams(target.slice(index + 1)));
}

/**
 * Restores only a management entry this SPA serves, with the filters that were in the address.
 * Anything else (external address, unknown route, malformed object id) falls back to the account
 * list, so a requested target can never point outside this application.
 */
function detailId(path: string, prefix: string): string | undefined {
  if (!path.startsWith(prefix)) return undefined;
  const id = path.slice(prefix.length);
  return uuidPattern.test(id) ? id : undefined;
}

function listRestoreTarget(
  path: string,
  query: Record<string, unknown>,
): RestoreTarget | undefined {
  if (path === "/accounts") {
    return { kind: "accounts", search: parseAccountSearch(query) };
  }
  if (path === "/teacher-applications") {
    return { kind: "applications", search: parseApplicationSearch(query) };
  }
  if (path === "/invite-teacher") {
    return { kind: "invite-teacher", search: parseInvitationSearch(query) };
  }
  if (path === "/courses") {
    return { kind: "courses", search: parseCourseAdminSearch(query) };
  }
  return undefined;
}

function detailRestoreTarget(
  path: string,
  query: Record<string, unknown>,
): RestoreTarget | undefined {
  const materialId = detailId(path, "/materials/");
  if (materialId) return { kind: "material-detail", materialId, search: query };
  const accountId = detailId(path, "/accounts/");
  if (accountId) return { kind: "account-detail", accountId };
  const applicationId = detailId(path, "/teacher-applications/");
  if (applicationId) return { kind: "application-detail", applicationId };
  const feedbackId = detailId(path, "/feedback/");
  if (feedbackId) return { kind: "feedback-detail", feedbackId };
  const itemId = detailId(path, "/maintenance/");
  if (itemId) {
    const transferId =
      typeof query.transferId === "string" && uuidPattern.test(query.transferId)
        ? query.transferId
        : undefined;
    return {
      kind: "maintenance-detail",
      itemId,
      ...(transferId === undefined ? {} : { transferId }),
    };
  }
  return undefined;
}

export function parseRestoreTarget(requested: string | undefined): RestoreTarget {
  const fallback: RestoreTarget = { kind: "accounts", search: parseAccountSearch({}) };
  if (!requested || !requested.startsWith("/") || requested.startsWith("//")) {
    return fallback;
  }
  const path = pathOf(requested);
  const query = queryOf(requested);
  const target = listRestoreTarget(path, query) ?? detailRestoreTarget(path, query);
  return target ?? fallback;
}

/** Address of the guarded entry a visitor asked for, kept for the post sign-in restore. */
export function targetOf(pathname: string, search: Record<string, unknown>): string {
  const params = new URLSearchParams();
  for (const [key, value] of Object.entries(search)) {
    if (typeof value === "string" || typeof value === "number") {
      params.set(key, String(value));
    }
  }
  const query = params.toString();
  return query === "" ? pathname : `${pathname}?${query}`;
}
