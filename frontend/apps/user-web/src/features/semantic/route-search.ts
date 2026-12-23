import { parseCourseReadingPath } from "@project2/api-client";

export function parseNetworkSearch(search: Record<string, unknown>): {
  courseId?: string;
  sectionId?: string;
} {
  const { courseId, sectionId } = search;
  if (typeof courseId !== "string") return {};
  const path = parseCourseReadingPath(`/courses/${courseId}`);
  if (path?.courseId !== courseId) return {};
  const section =
    typeof sectionId === "string"
      ? parseCourseReadingPath(`/courses/${courseId}/sections/${sectionId}`)
      : undefined;
  return {
    courseId: courseId.toLowerCase(),
    sectionId:
      typeof sectionId === "string" && section?.sectionId === sectionId
        ? sectionId.toLowerCase()
        : undefined,
  };
}
