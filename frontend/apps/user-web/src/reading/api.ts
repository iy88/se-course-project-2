import type { QaTarget } from "./types";
import type { components } from "@project2/api-client";
import { api } from "../api";

export type CourseDetail = components["schemas"]["CourseDetail"];
export type CourseOutline = components["schemas"]["CourseOutline"];
export type CourseSectionBody = components["schemas"]["CourseSectionBody"];
export type SectionPrefetchTooLarge = components["schemas"]["SectionPrefetchTooLarge"];
export type SectionMaterialReference = components["schemas"]["SectionMaterialReference"];
export type LearningVisitRequest = components["schemas"]["LearningVisitRequest"];
export type FeedbackSubmitRequest =
  | components["schemas"]["SubmitFeedbackRequest"]
  | (QaTarget & { description: string });
export type FeedbackSubmitResult = components["schemas"]["FeedbackSubmitResult"];

const uuid = /^[a-f0-9]{8}(?:-[a-f0-9]{4}){3}-[a-f0-9]{12}$/iu;

function resourceId(value: string): string {
  if (!uuid.test(value)) throw new TypeError("Expected a UUID resource identifier.");
  return encodeURIComponent(value);
}

/** Guards route params before any reading request or href is built from them. */
export function isResourceId(value: string): boolean {
  return uuid.test(value);
}

function coursePath(courseId: string): string {
  return `/courses/${resourceId(courseId)}`;
}

function sectionPath(courseId: string, sectionId: string): string {
  return `${coursePath(courseId)}/sections/${resourceId(sectionId)}`;
}

export const coursePageSize = 5;

export function loadCourseDetail(
  courseId: string,
  signal?: AbortSignal,
  filter?: {
    materialScope: "PUBLIC" | "ALL";
    page?: number;
    mediaType?: string;
    materialVersionId?: string;
  },
) {
  const query = filter ? { page: 1, size: coursePageSize, ...filter } : undefined;
  return api.request<CourseDetail>(coursePath(courseId), { signal, query });
}

export function loadCourseOutline(courseId: string, signal?: AbortSignal) {
  return api.request<CourseOutline>(`${coursePath(courseId)}/toc`, { signal });
}

type ReadOptions = { contentId?: string; maxBytes?: number; signal?: AbortSignal };

/** C-04 read. The prefetch mode asks for `maxBytes`; the direct read asks for neither. */
export function readCourseSection(courseId: string, sectionId: string, options: ReadOptions = {}) {
  return api.request<CourseSectionBody | SectionPrefetchTooLarge>(
    sectionPath(courseId, sectionId),
    {
      query: { contentId: options.contentId, maxBytes: options.maxBytes },
      signal: options.signal,
    },
  );
}

/** C-04 cache revalidation: 204 without a body, no access event and no material signing. */
export function validateCachedSection(
  courseId: string,
  sectionId: string,
  contentId: string,
  signal?: AbortSignal,
) {
  return api.request<void>(sectionPath(courseId, sectionId), {
    query: { contentId: resourceId(contentId), validateOnly: true },
    signal,
  });
}

/** The independent confirmation; the server deduplicates by account and `visitId`. */
export function recordLearningVisit(body: LearningVisitRequest) {
  return api.request<void>("/learning/visits", { method: "POST", body });
}

export function submitFeedback(body: FeedbackSubmitRequest, idempotencyKey: string) {
  return api.request<FeedbackSubmitResult>("/feedbacks", {
    method: "POST",
    body,
    headers: { "Idempotency-Key": idempotencyKey },
  });
}

export function isPrefetchTooLarge(
  value: CourseSectionBody | SectionPrefetchTooLarge,
): value is SectionPrefetchTooLarge {
  return "prefetchOutcome" in value && value.prefetchOutcome === "TOO_LARGE";
}
