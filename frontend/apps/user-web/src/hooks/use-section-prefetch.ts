import { useEffect } from "react";
import type { CourseOutline } from "../reading/api";
import { flattenOutline, prefetchCandidates } from "../reading/prefetch-budget";
import { prefetchSections } from "../reading/prefetch";
import { releasePrefetchSession, startPrefetchSession } from "../reading/prefetch-session";
import { isSectionCached, sectionCacheKey } from "../reading/section-cache";

type Options = {
  courseId: string;
  /** Account identity is part of the session key so a switch cancels the old pass. */
  accountKey: string;
  outline: CourseOutline | undefined;
  currentSectionId: string;
  enabled: boolean;
};

/**
 * Prefetches the neighbours once the current body is rendered. The pass is cancelled when the
 * section, the course version or the account changes; it never confirms a visit by itself.
 */
export function useSectionPrefetch({
  courseId,
  accountKey,
  outline,
  currentSectionId,
  enabled,
}: Options) {
  useEffect(() => {
    if (!enabled || !outline) return;
    const contentId = outline.contentId;
    const entries = flattenOutline(outline);
    const candidates = prefetchCandidates(entries, currentSectionId).filter(
      (entry) => !isSectionCached(courseId, contentId, entry.sectionId),
    );
    if (candidates.length === 0) return;
    const windowKeys = [currentSectionId, ...candidates.map(({ sectionId }) => sectionId)].map(
      (sectionId) => sectionCacheKey(courseId, contentId, sectionId),
    );
    startPrefetchSession(`${accountKey}:${courseId}:${contentId}:${currentSectionId}`, (signal) =>
      prefetchSections({ courseId, contentId, candidates, windowKeys, signal }),
    );
    return () => releasePrefetchSession();
  }, [accountKey, courseId, currentSectionId, enabled, outline]);
}
