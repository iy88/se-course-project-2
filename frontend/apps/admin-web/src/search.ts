import type { components } from "@project2/api-client";

type AccountRole = components["schemas"]["AccountRole"];
type AccountStatus = components["schemas"]["AccountStatus"];
type TeacherQualificationStatus = components["schemas"]["TeacherQualificationStatus"];
type ApplicationStatus = components["schemas"]["TeacherApplicationStatus"];

export const accountSorts = ["createdAt,desc", "createdAt,asc", "displayName,asc"] as const;
export const applicationSorts = ["submittedAt,asc", "submittedAt,desc"] as const;
export const pageSizes = [10, 20, 50] as const;

export type AccountSearch = {
  page: number;
  size: number;
  sort: (typeof accountSorts)[number];
  query?: string;
  role?: AccountRole;
  teacherQualificationStatus?: TeacherQualificationStatus;
  accountStatus?: AccountStatus;
};

export type ApplicationSearch = {
  page: number;
  size: number;
  sort: (typeof applicationSorts)[number];
  applicationStatus?: ApplicationStatus;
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

function text(value: unknown): string | undefined {
  return typeof value === "string" && value.trim() !== "" ? value.trim() : undefined;
}

function sortOf<T extends string>(value: unknown, allowed: readonly T[], fallback: T): T {
  return oneOf(value, allowed) ?? fallback;
}

/** Query-string form of the account list; unknown or malformed values fall back to first page. */
export function parseAccountSearch(search: Record<string, unknown>): AccountSearch {
  return {
    page: positiveInteger(search.page, 1),
    size: pageSize(search.size),
    sort: sortOf(search.sort, accountSorts, "createdAt,desc"),
    query: text(search.query),
    role: oneOf(search.role, roles),
    teacherQualificationStatus: oneOf(search.teacherQualificationStatus, qualificationStatuses),
    accountStatus: oneOf(search.accountStatus, accountStatuses),
  };
}

/** Query-string form of the teacher application list. */
export function parseApplicationSearch(search: Record<string, unknown>): ApplicationSearch {
  return {
    page: positiveInteger(search.page, 1),
    size: pageSize(search.size),
    sort: sortOf(search.sort, applicationSorts, "submittedAt,asc"),
    applicationStatus: oneOf(search.applicationStatus, applicationStatuses),
  };
}
