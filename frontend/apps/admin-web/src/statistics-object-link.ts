export type StatisticsObjectTarget =
  | { objectType: "course"; objectId: string }
  | { objectType: "section"; objectId: string; courseId: string }
  /** Optional course context for a material. */
  | { objectType: "material"; objectId: string; courseId?: string };

/** Entry link from a real course, section or material detail into the object statistics page. */
export function objectStatisticsHref(target: StatisticsObjectTarget): string {
  const params = new URLSearchParams({
    objectType: target.objectType,
    objectId: target.objectId,
  });
  if (target.objectType !== "course" && target.courseId !== undefined) {
    params.set("courseId", target.courseId);
  }
  return `/statistics/objects?${params.toString()}`;
}
