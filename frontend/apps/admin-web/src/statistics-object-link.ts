import type { StatisticsObjectType } from "./api";

export type StatisticsObjectTarget = {
  objectType: StatisticsObjectType;
  objectId: string;
  /** Required to resolve a section's course detail; optional context for a material. */
  courseId?: string;
};

/** Entry link from a real course, section or material detail into the object statistics page. */
export function objectStatisticsHref(target: StatisticsObjectTarget): string {
  const params = new URLSearchParams({
    objectType: target.objectType,
    objectId: target.objectId,
  });
  if (target.courseId !== undefined && target.objectType !== "course") {
    params.set("courseId", target.courseId);
  }
  return `/statistics/objects?${params.toString()}`;
}
