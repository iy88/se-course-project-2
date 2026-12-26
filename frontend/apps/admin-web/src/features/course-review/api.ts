import type { components } from "@project2/api-client";
import { api } from "../../api";

export type CourseReviewQueuePage = components["schemas"]["CourseReviewQueuePage"];
export type CourseReviewRequestView = components["schemas"]["CourseReviewRequestView"];
export type CourseReviewType = components["schemas"]["CourseReviewType"];
export type CourseReviewDecision = components["schemas"]["CourseReviewDecision"];
export type FrozenCourseReviewDetails = components["schemas"]["FrozenCourseReviewDetails"];
export type CourseTaxonomyEntry = components["schemas"]["CourseTaxonomyEntry"];
export type CourseTaxonomyEntryPage = components["schemas"]["CourseTaxonomyEntryPage"];
export type CourseTaxonomyAdminUpdate = components["schemas"]["CourseTaxonomyAdminUpdate"];
export type PublicationRetryAccepted = components["schemas"]["PublicationRetryAccepted"];
export type CourseTaxonomyKind = "category" | "tag";

const reviewStatuses = ["OPEN", "APPROVED", "REJECTED", "WITHDRAWN"] as const;
export type CourseReviewStatus = (typeof reviewStatuses)[number];
export const courseReviewStatuses = reviewStatuses;
export const courseReviewTypes: CourseReviewType[] = [
  "FIRST_PUBLISH",
  "UPDATE_PUBLISH",
  "PRACTICE_UPDATE",
  "REPUBLISH",
  "OFFLINE",
];

function segment(value: string): string {
  return encodeURIComponent(value);
}

export const courseReviewApi = {
  allCourses(query: { page: number; size: number; keyword?: string }) {
    return api.request<components["schemas"]["AdminCoursePage"]>("/admin/courses", { query });
  },
  list(query: {
    page?: number;
    size?: number;
    type?: CourseReviewType;
    status?: CourseReviewStatus;
  }) {
    return api.request<CourseReviewQueuePage>("/admin/course-review-requests", { query });
  },
  detail(requestId: string) {
    return api.request<FrozenCourseReviewDetails>(
      `/admin/course-review-requests/${segment(requestId)}`,
    );
  },
  decide(requestId: string, body: CourseReviewDecision) {
    return api.request<CourseReviewRequestView>(
      `/review-requests/${segment(requestId)}/decisions`,
      { method: "POST", body },
    );
  },
  retryPublication(contentId: string, idempotencyKey: string) {
    return api.request<PublicationRetryAccepted>(
      `/admin/course-publications/${segment(contentId)}/retry`,
      { method: "POST", headers: { "Idempotency-Key": idempotencyKey } },
    );
  },
  listTaxonomy(
    kind: CourseTaxonomyKind,
    query: { keyword?: string; page?: number; size?: number } = {},
  ) {
    return api.request<CourseTaxonomyEntryPage>("/course-taxonomy", {
      query: { kind, ...query },
    });
  },
  manageTaxonomy(directoryId: string, kind: CourseTaxonomyKind, body: CourseTaxonomyAdminUpdate) {
    return api.request<CourseTaxonomyEntry>(`/admin/course-taxonomy/${segment(directoryId)}`, {
      method: "PUT",
      query: { kind },
      body,
    });
  },
};
