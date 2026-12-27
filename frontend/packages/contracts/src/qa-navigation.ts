import type { components } from "./generated";

type QaCreateSessionRequest = components["schemas"]["QaCreateSessionRequest"];

const uuid = /^[a-f0-9]{8}(?:-[a-f0-9]{4}){3}-[a-f0-9]{12}$/iu;

function resourceId(value: string): string {
  if (!uuid.test(value)) throw new TypeError("Expected a UUID resource identifier.");
  return value;
}

export const qaRoute = "/qa";
export const qaSessionRoute = "/qa/$sessionId";

export type QaRouteSearch = {
  courseId?: string;
  sectionId?: string;
  materialVersionId?: string;
  practiceVersionId?: string;
  questionIndex?: number;
};

export type QaPathSelection = {
  sessionId: string | null;
};

export function qaSessionHref(sessionId?: string | null): string {
  if (sessionId === undefined || sessionId === null) return qaRoute;
  return `${qaRoute}/${resourceId(sessionId)}`;
}

export function qaEntryHref(search: QaRouteSearch = {}): string {
  const query = new URLSearchParams();
  if (search.courseId !== undefined) query.set("courseId", resourceId(search.courseId));
  if (search.sectionId !== undefined) query.set("sectionId", resourceId(search.sectionId));
  if (search.materialVersionId !== undefined) {
    query.set("materialVersionId", resourceId(search.materialVersionId));
  }
  if (search.practiceVersionId !== undefined) {
    query.set("practiceVersionId", resourceId(search.practiceVersionId));
    if (search.questionIndex !== undefined) {
      query.set("questionIndex", String(validQuestion(search.questionIndex)));
    }
  }
  const serialized = query.toString();
  return serialized.length === 0 ? qaRoute : `${qaRoute}?${serialized}`;
}

export function parseQaPath(pathname?: string): QaPathSelection | undefined {
  if (!pathname) return undefined;
  const parts = pathname.replace(/\/+$/u, "").split("/");
  if (parts[0] !== "" || parts[1] !== "qa") return undefined;
  if (parts.length === 2) return { sessionId: null };
  if (parts.length === 3 && uuid.test(parts[2] ?? "")) return { sessionId: parts[2] ?? null };
  return undefined;
}

function validQuestion(value: number) {
  if (!Number.isInteger(value) || value < 0 || value >= 40)
    throw new TypeError("Invalid question.");
  return value;
}

export function parseQaRouteSearch(search: Record<string, unknown>): QaRouteSearch {
  const result: QaRouteSearch = {};
  for (const key of ["courseId", "sectionId", "materialVersionId", "practiceVersionId"] as const) {
    const value = search[key];
    if (typeof value === "string" && uuid.test(value)) result[key] = value;
  }
  const index = search.questionIndex;
  if (
    result.practiceVersionId &&
    (typeof index === "number" || typeof index === "string") &&
    /^(?:[0-9]|[1-3][0-9])$/u.test(String(index))
  )
    result.questionIndex = Number(index);
  return result;
}

/** A material question must preserve its course and optional source section. */
export function qaCreateSessionRequest(search: QaRouteSearch): QaCreateSessionRequest {
  const courseId = search.courseId === undefined ? undefined : resourceId(search.courseId);
  const sectionId = search.sectionId === undefined ? undefined : resourceId(search.sectionId);
  const materialVersionId =
    search.materialVersionId === undefined ? undefined : resourceId(search.materialVersionId);
  if (search.practiceVersionId !== undefined) {
    if (!courseId || materialVersionId)
      throw new TypeError("A practice requires one course and no material.");
    return {
      origin: "PRACTICE",
      courseId,
      practiceVersionId: resourceId(search.practiceVersionId),
      ...(sectionId ? { sectionId } : {}),
      ...(search.questionIndex !== undefined
        ? { questionIndex: validQuestion(search.questionIndex) }
        : {}),
    };
  }
  if (materialVersionId !== undefined) {
    if (!courseId) throw new TypeError("A material question requires a source course.");
    return sectionId
      ? { origin: "MATERIAL", materialVersionId, courseId, sectionId }
      : { origin: "MATERIAL", materialVersionId, courseId };
  }
  if (courseId !== undefined && sectionId !== undefined) {
    return { origin: "SECTION", courseId, sectionId };
  }
  if (courseId !== undefined) return { origin: "COURSE", courseId };
  return { origin: "DIRECT" };
}

export function qaCitationOpenHref(
  target: {
    sessionId: string;
    answerVersionId: string;
    citationId: string;
  },
  visitId?: string,
): string {
  const path = `/api/v1/qa/sessions/${resourceId(target.sessionId)}/answers/${resourceId(
    target.answerVersionId,
  )}/citations/${resourceId(target.citationId)}/open`;
  return visitId === undefined ? path : `${path}?visitId=${resourceId(visitId)}`;
}

export function qaAttachmentOpenHref(target: { sessionId: string; attachmentId: string }): string {
  return `/api/v1/qa/sessions/${resourceId(target.sessionId)}/attachments/${resourceId(
    target.attachmentId,
  )}/open`;
}
