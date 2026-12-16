import type { CourseOutline } from "./api";

/** Shared tab budget for one course reading; the contract fixes it at 256 KiB. */
export const PREFETCH_BUDGET_BYTES = 262_144;

/** One neighbour on each side of the current section; both sides share the budget. */
export const PREFETCH_RADIUS = 1;

export type OutlineEntry = {
  sectionId: string;
  title: string;
  chapterId: string;
  chapterTitle: string;
};

function bySeq<T extends { seq: number }>(left: T, right: T): number {
  return left.seq - right.seq;
}

/** Flattens the chapter tree into the reading order the neighbour rule follows. */
export function flattenOutline(outline: CourseOutline): OutlineEntry[] {
  return [...outline.chapters].sort(bySeq).flatMap((chapter) =>
    [...chapter.sections].sort(bySeq).map((section) => ({
      sectionId: section.sectionId,
      title: section.title,
      chapterId: chapter.chapterId,
      chapterTitle: chapter.title,
    })),
  );
}

/**
 * Candidates ordered by distance from the current section. At an equal distance the next section
 * comes first because reading continues forward; both sides may cross chapter boundaries.
 */
export function prefetchCandidates(
  entries: readonly OutlineEntry[],
  currentSectionId: string,
  radius = PREFETCH_RADIUS,
): OutlineEntry[] {
  const index = entries.findIndex(({ sectionId }) => sectionId === currentSectionId);
  if (index < 0) return [];
  const candidates: OutlineEntry[] = [];
  for (let distance = 1; distance <= radius; distance += 1) {
    const forward = entries[index + distance];
    if (forward) candidates.push(forward);
    const backward = entries[index - distance];
    if (backward) candidates.push(backward);
  }
  return candidates;
}

/** The chapter that owns a section, used by the chapter feedback entry. */
export function chapterOf(outline: CourseOutline, sectionId: string): OutlineEntry | undefined {
  return flattenOutline(outline).find((entry) => entry.sectionId === sectionId);
}

/** The first section of the course, used by the start-reading entry. */
export function firstSectionOf(outline: CourseOutline): OutlineEntry | undefined {
  return flattenOutline(outline)[0];
}
