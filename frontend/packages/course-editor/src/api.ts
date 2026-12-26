import type { components } from "@project2/api-client";
import type {
  ConfirmedMaterialUpload,
  MaterialCreated,
  MaterialVersionCreated,
  MaterialVersionView,
} from "@project2/api-client/material";
import { UPLOAD_CONFIRM_TIMEOUT_MS } from "@project2/api-client/object-upload";
import { api } from "@project2/api-client/session-client";

export type CourseAuthoringPage = components["schemas"]["CourseAuthoringPage"];
export type CourseDraftView = components["schemas"]["CourseDraftView"];
export type CourseDraftRevision = components["schemas"]["CourseDraftRevision"];
export type CourseDraftStructureView = components["schemas"]["CourseDraftStructureView"];
export type CourseDraftStructureUpdate = components["schemas"]["CourseDraftStructureUpdate"];
export type CourseDraftChapterInput = components["schemas"]["CourseDraftChapterInput"];
export type CourseDraftBindingView = components["schemas"]["CourseDraftBindingView"];
export type CourseDraftMaterialView = components["schemas"]["CourseDraftMaterialView"];
export type CreatedCourseDraftMaterial = components["schemas"]["CreatedCourseDraftMaterial"];
export type CourseDraftBindingsUpdate = components["schemas"]["CourseDraftBindingsUpdate"];
export type CourseDraftSectionBody = components["schemas"]["CourseDraftSectionBody"];
export type CourseDraftTaxonomyView = components["schemas"]["CourseDraftTaxonomyView"];
export type CourseDraftTaxonomyUpdate = components["schemas"]["CourseDraftTaxonomyUpdate"];
export type CourseCoverUploadRequest = components["schemas"]["CourseCoverUploadRequest"];
export type CourseCoverUploadTicket = components["schemas"]["CourseCoverUploadTicket"];
export type CourseCoverUpdate = components["schemas"]["CourseCoverUpdate"];
export type CourseTaxonomyEntry = components["schemas"]["CourseTaxonomyEntry"];
export type CourseTaxonomyEntryPage = components["schemas"]["CourseTaxonomyEntryPage"];
export type CourseTaxonomyTarget = components["schemas"]["CourseTaxonomyTarget"];
export type CourseReviewRequestView = components["schemas"]["CourseReviewRequestView"];
export type CourseReviewSubmission = components["schemas"]["CourseReviewSubmission"];
export type CourseOfflineSubmission = components["schemas"]["CourseOfflineSubmission"];
export type SectionMaterialReference = components["schemas"]["SectionMaterialReference"];
export type CreateCourseRequest = components["schemas"]["CreateCourseRequest"];
export type CreatedCourseDraft = components["schemas"]["CreatedCourseDraft"];
export type PickerMaterialRow = components["schemas"]["PickerMaterialRow"];
export type PickerMaterialPage = components["schemas"]["PickerMaterialPage"];
export type CourseTaxonomyKind = "category" | "tag";
export type {
  ConfirmedMaterialUpload,
  MaterialCreated,
  MaterialVersionCreated,
  MaterialVersionView,
};

function segment(value: string): string {
  return encodeURIComponent(value);
}

export const courseAuthoringApi = {
  listMyCourses(query: { page?: number; size?: number; keyword?: string } = {}) {
    return api.request<CourseAuthoringPage>("/me/courses", { query });
  },
  createCourse(body: CreateCourseRequest) {
    return api.request<CreatedCourseDraft>("/courses", { method: "POST", body });
  },
  getDraft(courseId: string) {
    return api.request<CourseDraftView>(`/courses/${segment(courseId)}/draft`);
  },
  savePractice(courseId: string, body: components["schemas"]["PracticeEdit"]) {
    return api.request<CourseDraftRevision>(`/courses/${segment(courseId)}/draft/practice`, {
      method: "PUT",
      body,
    });
  },
  saveDraftMetadata(courseId: string, body: components["schemas"]["CourseDraftMetadataUpdate"]) {
    return api.request<CourseDraftRevision>(`/courses/${segment(courseId)}/draft`, {
      method: "PUT",
      body,
    });
  },
  createDraftMaterial(
    courseId: string,
    body: components["schemas"]["MaterialCreateRequest"],
    idempotencyKey: string,
  ) {
    return api.request<MaterialCreated>(`/courses/${segment(courseId)}/draft/materials`, {
      method: "POST",
      body,
      headers: { "Idempotency-Key": idempotencyKey },
    });
  },
  createMaterialVersion(
    materialId: string,
    body: components["schemas"]["MaterialVersionCreateRequest"],
  ) {
    return api.request<MaterialVersionCreated>(`/materials/${segment(materialId)}/versions`, {
      method: "POST",
      body,
    });
  },
  submitMaterialVersion(versionId: string, idempotencyKey: string) {
    return api.request<MaterialVersionView>(`/material-versions/${segment(versionId)}/submit`, {
      method: "POST",
      headers: { "Idempotency-Key": idempotencyKey },
    });
  },
  beginCoverUpload(courseId: string, body: CourseCoverUploadRequest) {
    return api.request<CourseCoverUploadTicket>(
      `/courses/${segment(courseId)}/draft/cover-uploads`,
      {
        method: "POST",
        body,
      },
    );
  },
  saveDraftCover(courseId: string, body: CourseCoverUpdate) {
    return api.request<CourseDraftRevision>(`/courses/${segment(courseId)}/draft/cover`, {
      method: "PUT",
      body,
      ...(body.uploadId === null ? {} : { timeout: UPLOAD_CONFIRM_TIMEOUT_MS }),
    });
  },
  saveDraftStructure(courseId: string, body: CourseDraftStructureUpdate) {
    return api.request<CourseDraftStructureView>(`/courses/${segment(courseId)}/draft/structure`, {
      method: "PUT",
      body,
    });
  },
  saveDraftBindings(courseId: string, body: CourseDraftBindingsUpdate) {
    return api.request<CourseDraftBindingsUpdate>(`/courses/${segment(courseId)}/draft/bindings`, {
      method: "PUT",
      body,
    });
  },
  listDraftMaterialOptions(
    courseId: string,
    query: {
      contentId: string;
      draftRevision: number;
      page?: number;
      size?: number;
      keyword?: string;
    },
  ) {
    return api.request<PickerMaterialPage>(`/courses/${segment(courseId)}/draft/material-options`, {
      query,
    });
  },
  getDraftSectionBody(courseId: string, sectionId: string) {
    return api.request<CourseDraftSectionBody>(
      `/courses/${segment(courseId)}/draft/sections/${segment(sectionId)}/body`,
    );
  },
  saveDraftSectionBody(courseId: string, sectionId: string, body: CourseDraftSectionBody) {
    return api.request<CourseDraftSectionBody>(
      `/courses/${segment(courseId)}/draft/sections/${segment(sectionId)}/body`,
      { method: "PUT", body },
    );
  },
  getDraftTaxonomy(courseId: string) {
    return api.request<CourseDraftTaxonomyView>(`/courses/${segment(courseId)}/draft/taxonomy`);
  },
  saveDraftTaxonomy(courseId: string, body: CourseDraftTaxonomyUpdate) {
    return api.request<CourseDraftTaxonomyView>(`/courses/${segment(courseId)}/draft/taxonomy`, {
      method: "PUT",
      body,
    });
  },
  listTaxonomy(
    kind: CourseTaxonomyKind,
    query: { keyword?: string; page?: number; size?: number } = {},
  ) {
    return api.request<CourseTaxonomyEntryPage>("/course-taxonomy", {
      query: { kind, ...query },
    });
  },
  submitReview(courseId: string, body: CourseReviewSubmission) {
    return api.request<CourseReviewRequestView>(`/courses/${segment(courseId)}/review-requests`, {
      method: "POST",
      body,
    });
  },
  submitOffline(courseId: string, body: CourseOfflineSubmission) {
    return api.request<CourseReviewRequestView>(`/courses/${segment(courseId)}/offline-requests`, {
      method: "POST",
      body,
    });
  },
  withdrawReview(requestId: string) {
    return api.request<CourseReviewRequestView>(`/review-requests/${segment(requestId)}/withdraw`, {
      method: "POST",
    });
  },
};
