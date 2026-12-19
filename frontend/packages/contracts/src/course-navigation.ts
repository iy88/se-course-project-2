export const courseDetailRoute = "/courses/$courseId";
export const courseSectionRoute = "/courses/$courseId/sections/$sectionId";

const uuid = /^[a-f0-9]{8}(?:-[a-f0-9]{4}){3}-[a-f0-9]{12}$/iu;

function resourceId(value: string): string {
  if (!uuid.test(value)) throw new TypeError("Expected a UUID resource identifier.");
  return value;
}

export function courseHref(courseId: string, sectionId?: string): string {
  const course = `/courses/${resourceId(courseId)}`;
  return sectionId === undefined ? course : `${course}/sections/${resourceId(sectionId)}`;
}

export function sectionReferenceHref(
  target: {
    courseId: string;
    contentId: string;
    sectionId: string;
    referenceId: string;
    materialVersionId?: string;
  },
  visitId: string,
  materialVersionId?: string,
): string {
  const route = courseHref(target.courseId, target.sectionId);
  const query = new URLSearchParams({
    contentId: resourceId(target.contentId),
    visitId: resourceId(visitId),
  });
  const versionId = target.materialVersionId ?? materialVersionId;
  if (versionId !== undefined) query.set("versionId", resourceId(versionId));
  return `/api/v1${route}/references/${resourceId(target.referenceId)}/open?${query}`;
}

export function parseCourseReadingPath(pathname?: string) {
  if (!pathname) return undefined;
  const parts = pathname.replace(/\/+$/u, "").split("/");
  if (parts[0] !== "" || parts[1] !== "courses" || !uuid.test(parts[2] ?? "")) return undefined;
  const courseId = parts[2];
  if (parts.length === 3) return { courseId };
  if (parts.length === 5 && parts[3] === "sections" && uuid.test(parts[4])) {
    return { courseId, sectionId: parts[4] };
  }
  return undefined;
}
