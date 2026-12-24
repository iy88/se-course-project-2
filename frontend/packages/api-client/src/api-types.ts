import type { components } from "@project2/contracts";

type Schemas = components["schemas"];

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

export type AccountRequest = <T>(path: string, options?: Options) => Promise<T>;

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
export type RequestOptions = { signal?: AbortSignal; indexVersion?: string };
export type PageQuery = { page?: number; size?: number; sort?: string };
export type AccountListQuery = PageQuery & {
  query?: string;
  role?: Schemas["AccountRole"];
  teacherQualificationStatus?: Schemas["TeacherQualificationStatus"];
  accountStatus?: Schemas["AccountStatus"];
};
export type ApplicationListQuery = PageQuery & {
  applicationStatus?: Schemas["TeacherApplicationStatus"];
};
export type TeacherInvitationListQuery = PageQuery & {
  invitationStatus?: Schemas["TeacherInvitationStatus"];
};
