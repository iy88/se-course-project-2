import type { components } from "@project2/api-client";
import type { CourseOutline } from "../reading/api";

export type RecentCoursesResponse = components["schemas"]["RecentCourses"];
export type RecentCourse = components["schemas"]["RecentCourse"];
export type RecentBrowsingPage = components["schemas"]["RecentBrowsingPage"];
export type BrowseDay = components["schemas"]["BrowseDay"];
export type BrowseCourseItem = components["schemas"]["BrowseCourseItem"];
export type BrowsePeriod = components["schemas"]["BrowsePeriod"];

export const recentCoursesQueryKey = ["protected", "recent-courses"] as const;
export const recentBrowsingQueryKey = ["protected", "recent-browsing"] as const;
export const recentLearningQueryKeys = [recentCoursesQueryKey, recentBrowsingQueryKey] as const;

export function courseSectionProgress(course: RecentCourse, outline: CourseOutline) {
  const currentSections = new Set<string>();
  let total = 0;
  for (const chapter of outline.chapters) {
    for (const section of chapter.sections) {
      currentSections.add(section.sectionId);
      total += 1;
    }
  }
  const visited = new Set(
    course.visitedSectionIds.filter((sectionId) => currentSections.has(sectionId)),
  ).size;
  return { visited, total };
}
