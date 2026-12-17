import { createApiClient, type components, type paths } from "@project2/api-client";
import { maintenanceMethods } from "@project2/api-client/maintenance";
import { materialMethods } from "@project2/api-client/material";

// The shared client reports an expired session through this hook. The shell installs it once so
// any business request that returns 401 drops the local identity in one place.
let unauthorizedHandler: (() => void) | undefined;

const client = createApiClient(() => {
  unauthorizedHandler?.();
});

type Schemas = components["schemas"];

export type ModelCallAttempt = Schemas["ModelCallAttempt"];
export type ModelCallOperation = ModelCallAttempt["operation"];
export type ModelCallOutcome = Schemas["ModelCallOutcome"];
export type ModelCallPurpose = Schemas["ModelCallPurpose"];

/** ST-06/ST-07 share one half-open window and the same optional filters. */
export type ModelUsageFilters = {
  from: string;
  to: string;
  model?: string;
  purpose?: ModelCallPurpose;
  outcome?: ModelCallOutcome;
};

export type ModelCallQuery = ModelUsageFilters & { page: number; size: number };

/** Daily buckets are read only when the caller sets `includeDaily`; the summary itself is unchanged. */
export type ModelUsageSummaryQuery = ModelUsageFilters & { includeDaily?: boolean };

export type ModelUsageSummary =
  paths["/admin/llm-calls/summary"]["get"]["responses"][200]["content"]["application/json"];
export type ModelUsageByModel = ModelUsageSummary["byModel"][number];
export type ModelDailyUsage = NonNullable<ModelUsageSummary["daily"]>[number];
export type ModelCallPage =
  paths["/admin/llm-calls"]["get"]["responses"][200]["content"]["application/json"];

export type FeedbackStage = "pending" | "in_progress" | "replied";
export type FeedbackInboxStage = "pending" | "in_progress";
export type FeedbackInboxItem = Schemas["FeedbackInboxItem"];
export type FeedbackInboxPage = Schemas["FeedbackInboxPage"];
export type FeedbackDetail = Schemas["FeedbackDetail"];
export type FeedbackAssignmentRequest = Schemas["FeedbackAssignmentRequest"];
export type FeedbackAssignmentResult = Schemas["FeedbackAssignmentResult"];
export type FeedbackConclusionRequest = Schemas["FeedbackConclusionRequest"];
export type FeedbackConcluded = Schemas["FeedbackConcluded"];
export type FeedbackAccepted = Schemas["FeedbackAccepted"];
export type CourseDraftView = Schemas["CourseDraftView"];

export type FeedbackInboxQuery = {
  stage?: FeedbackInboxStage;
  fallback?: boolean;
  page: number;
  size: number;
};

/** ST-05 reads one rolling window that ends at the server read time. */
export type StatisticsPeriod = "7d" | "30d";
export type StatisticsObjectType = "course" | "section" | "material";

export type LearningStatistics = Schemas["AdminLearningStatistics"];
export type LearningDailyBucket = LearningStatistics["daily"][number];
export type FeedbackStatistics = Schemas["AdminFeedbackStatistics"];
export type FeedbackDailyBucket = FeedbackStatistics["daily"][number];
export type ObjectStatistics = Schemas["AdminObjectStatistics"];
export type ObjectDailyBucket = ObjectStatistics["daily"][number];

export type CourseCatalogPage =
  paths["/courses"]["get"]["responses"][200]["content"]["application/json"];
export type CourseCatalogItem = CourseCatalogPage["items"][number];
export type CourseAuthoringPage =
  paths["/me/courses"]["get"]["responses"][200]["content"]["application/json"];
export type CourseDetail = Schemas["CourseDetail"];
export type MaterialCatalogPage =
  paths["/materials/management"]["get"]["responses"][200]["content"]["application/json"];
export type MaterialCatalogItem = MaterialCatalogPage["items"][number];
export type MaterialManagement = Schemas["MaterialManagementView"];

/** The object dimension is one pair: a type alone or an identifier alone is not a query. */
export type ObjectStatisticsQuery = {
  period: StatisticsPeriod;
  objectType: StatisticsObjectType;
  objectId: string;
};

const uuidPattern = /^[0-9a-f]{8}(?:-[0-9a-f]{4}){3}-[0-9a-f]{12}$/iu;

/** The one UUID shape rule shared by path segments and statistics filters. */
export function isUuid(value: string): boolean {
  return uuidPattern.test(value);
}

/** Rejects anything that is not an opaque UUID before it reaches a path segment. */
function resourceId(value: string): string {
  if (!isUuid(value)) {
    throw new TypeError("Expected a UUID resource identifier.");
  }
  return encodeURIComponent(value);
}

/** Rejects a filter value that the contract would refuse as a query parameter. */
function uuidValue(value: string): string {
  if (!isUuid(value)) {
    throw new TypeError("Expected a UUID filter value.");
  }
  return value;
}

type ApiRequest = typeof client.request;

function modelUsageMethods(request: ApiRequest) {
  return {
    summary: (query: ModelUsageSummaryQuery) =>
      request<ModelUsageSummary>("/admin/llm-calls/summary", { query }),
    calls: (query: ModelCallQuery) => request<ModelCallPage>("/admin/llm-calls", { query }),
  };
}

function feedbackMethods(request: ApiRequest) {
  const detail = (feedbackId: string) => `/feedbacks/${resourceId(feedbackId)}`;
  return {
    inbox: (query: FeedbackInboxQuery) => request<FeedbackInboxPage>("/feedback-inbox", { query }),
    detail: (feedbackId: string) => request<FeedbackDetail>(detail(feedbackId)),
    assign: (feedbackId: string, body: FeedbackAssignmentRequest, idempotencyKey?: string) =>
      request<FeedbackAssignmentResult>(`${detail(feedbackId)}/assignment`, {
        method: "POST",
        body,
        ...(idempotencyKey === undefined ? {} : { headers: { "Idempotency-Key": idempotencyKey } }),
      }),
    accept: (feedbackId: string, expectedRevision: number) =>
      request<FeedbackAccepted>(`${detail(feedbackId)}/acceptance`, {
        method: "POST",
        query: { expectedRevision },
      }),
    conclude: (feedbackId: string, body: FeedbackConclusionRequest) =>
      request<FeedbackConcluded>(`${detail(feedbackId)}/conclusions`, {
        method: "POST",
        body,
      }),
  };
}

function statisticsMethods(request: ApiRequest) {
  return {
    learning: (period: StatisticsPeriod) =>
      request<LearningStatistics>("/admin/statistics", { query: { period } }),
    feedback: (period: StatisticsPeriod) =>
      request<FeedbackStatistics>("/admin/statistics/feedback", { query: { period } }),
    object: (query: ObjectStatisticsQuery) =>
      request<ObjectStatistics>("/admin/statistics/objects", {
        query: {
          period: query.period,
          objectType: query.objectType,
          objectId: uuidValue(query.objectId),
        },
      }),
  };
}

function catalogMethods(request: ApiRequest) {
  return {
    courses: (query: { page?: number; size?: number } = {}) =>
      request<CourseCatalogPage>("/courses", { query }),
    myCourses: (query: { page?: number; size?: number } = {}) =>
      request<CourseAuthoringPage>("/me/courses", { query }),
    course: (courseId: string) => request<CourseDetail>(`/courses/${resourceId(courseId)}`),
    draft: (courseId: string) => request<CourseDraftView>(`/courses/${resourceId(courseId)}/draft`),
    materials: (query: { page?: number; size?: number } = {}) =>
      request<MaterialCatalogPage>("/materials/management", { query }),
    material: (materialId: string) =>
      request<MaterialManagement>(`/materials/${resourceId(materialId)}/management`),
  };
}

export const api = {
  ...client,
  materials: materialMethods(client.request),
  maintenance: maintenanceMethods(client.request),
  adminModelUsage: modelUsageMethods(client.request),
  adminFeedback: feedbackMethods(client.request),
  adminStatistics: statisticsMethods(client.request),
  adminCatalog: catalogMethods(client.request),
};

export function setUnauthorizedHandler(handler: (() => void) | undefined) {
  unauthorizedHandler = handler;
}
