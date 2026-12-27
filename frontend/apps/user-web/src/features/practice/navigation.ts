const uuid = /^[a-f0-9]{8}(?:-[a-f0-9]{4}){3}-[a-f0-9]{12}$/iu;
export type PracticeSearch = { sectionId?: string; attemptId?: string };

export function practiceSearch(input: Record<string, unknown>): PracticeSearch {
  const search: PracticeSearch = {};
  for (const key of ["sectionId", "attemptId"] as const) {
    const value = input[key];
    if (typeof value === "string" && uuid.test(value)) search[key] = value;
  }
  return search;
}

export function practiceHref(
  courseId: string,
  sectionId?: string | null,
  attemptId?: string | null,
) {
  const query = new URLSearchParams();
  if (sectionId) query.set("sectionId", sectionId);
  if (attemptId) query.set("attemptId", attemptId);
  return "/practice/" + encodeURIComponent(courseId) + (query.size ? "?" + query.toString() : "");
}
