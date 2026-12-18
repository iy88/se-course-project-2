import type { components } from "@project2/api-client";
import type { CourseOutline } from "../reading/api";

export type PersonalRecords = components["schemas"]["PersonalLearningRecords"];
export type CourseRecord = PersonalRecords["courses"][number];

export const learningRecordsQueryKey = ["protected", "learning-records"] as const;

export function recentCourses(records: PersonalRecords, limit: number): CourseRecord[] {
  return [...records.courses]
    .sort(
      (left, right) =>
        Date.parse(right.visitedAt) - Date.parse(left.visitedAt) ||
        left.courseId.localeCompare(right.courseId),
    )
    .slice(0, limit);
}

export function courseSectionProgress(course: CourseRecord, outline: CourseOutline) {
  const currentSections = new Set<string>();
  let total = 0;
  for (const chapter of outline.chapters) {
    for (const section of chapter.sections) {
      currentSections.add(section.sectionId);
      total += 1;
    }
  }
  const visited = new Set(
    course.sections
      .map((section) => section.sectionId)
      .filter((sectionId) => currentSections.has(sectionId)),
  ).size;
  return { visited, total };
}

export function resumePosition(course: CourseRecord) {
  const positions = [
    ...course.sections.map((section) => ({
      sectionId: section.sectionId,
      title: section.title,
      visitedAt: section.visitedAt,
    })),
    ...course.materials.flatMap((material) =>
      material.sectionId
        ? [
            {
              sectionId: material.sectionId,
              title: course.sections.find((section) => section.sectionId === material.sectionId)
                ?.title,
              visitedAt: material.visitedAt,
            },
          ]
        : [],
    ),
  ];
  return positions.sort(latestFirst)[0];
}

export type RecentRecord = {
  key: string;
  kind: "课程" | "章节" | "资料";
  title: string;
  visitedAt: string;
  courseId?: string;
  courseTitle?: string;
  sectionId?: string;
  materialId?: string;
};

function latestFirst(left: { visitedAt: string }, right: { visitedAt: string }) {
  return Date.parse(right.visitedAt) - Date.parse(left.visitedAt);
}

export function recentRecords(records: PersonalRecords): RecentRecord[] {
  const items: RecentRecord[] = records.courses.flatMap((course) => [
    {
      key: `course:${course.courseId}`,
      kind: "课程" as const,
      title: course.title,
      visitedAt: course.visitedAt,
      courseId: course.courseId,
    },
    ...course.sections.map((section) => ({
      key: `section:${course.courseId}:${section.sectionId}`,
      kind: "章节" as const,
      title: section.title,
      visitedAt: section.visitedAt,
      courseId: course.courseId,
      courseTitle: course.title,
      sectionId: section.sectionId,
    })),
    ...course.materials.map((material) => ({
      key: `material:${course.courseId}:${material.materialId}:${material.sectionId ?? ""}`,
      kind: "资料" as const,
      title: material.title,
      visitedAt: material.visitedAt,
      courseId: course.courseId,
      courseTitle: course.title,
      sectionId: material.sectionId ?? undefined,
    })),
  ]);
  items.push(
    ...records.uncategorizedMaterials.map((material) => ({
      key: `material:${material.materialId}`,
      kind: "资料" as const,
      title: material.title,
      visitedAt: material.visitedAt,
      materialId: material.materialId,
    })),
  );
  const latest = new Map<string, RecentRecord>();
  for (const item of items) {
    const previous = latest.get(item.key);
    if (!previous || Date.parse(item.visitedAt) > Date.parse(previous.visitedAt)) {
      latest.set(item.key, item);
    }
  }
  return [...latest.values()].sort(
    (left, right) => latestFirst(left, right) || left.key.localeCompare(right.key),
  );
}
