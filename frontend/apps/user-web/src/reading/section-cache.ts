import type { CourseSectionBody } from "./api";
import { PREFETCH_BUDGET_BYTES } from "./prefetch-budget";

export type CachedSection = { body: CourseSectionBody; bytes: number };

// Tab memory only: no localStorage, IndexedDB or Service Worker cache. Only the body and its
// reference descriptions are stored; files, short-lived links and permissions never are.
const entries = new Map<string, CachedSection>();
let cachedBytes = 0;

function keyOf(courseId: string, contentId: string, sectionId: string): string {
  return `${courseId}:${contentId}:${sectionId}`;
}

export function sectionCacheKey(courseId: string, contentId: string, sectionId: string): string {
  return keyOf(courseId, contentId, sectionId);
}

function estimateBytes(body: CourseSectionBody): number {
  const payload = JSON.stringify({
    bodyMarkdown: body.bodyMarkdown,
    references: body.references,
  });
  return new TextEncoder().encode(payload).length;
}

/** Drops the oldest entries until the tab is back inside the shared byte budget. */
function evictBeyondBudget(protectedKeys: readonly string[]): void {
  while (cachedBytes > PREFETCH_BUDGET_BYTES && entries.size > 1) {
    const oldest = entries.keys();
    let victim: string | undefined;
    for (const key of oldest) {
      if (!protectedKeys.includes(key)) {
        victim = key;
        break;
      }
    }
    victim ??= Array.from(entries.keys())[0];
    const removed = entries.get(victim);
    entries.delete(victim);
    cachedBytes -= removed?.bytes ?? 0;
  }
}

export function getCachedSection(
  courseId: string,
  contentId: string,
  sectionId: string,
): CachedSection | undefined {
  return entries.get(keyOf(courseId, contentId, sectionId));
}

export function isSectionCached(courseId: string, contentId: string, sectionId: string): boolean {
  return entries.has(keyOf(courseId, contentId, sectionId));
}

/**
 * Stores a complete body. `windowKeys` are the current section and its neighbours; entries
 * outside that window are evicted first.
 */
export function storeCachedSection(
  body: CourseSectionBody,
  windowKeys: readonly string[] = [],
): CachedSection {
  const key = keyOf(body.courseId, body.contentId, body.sectionId);
  const bytes = body.prefetchBytes ?? estimateBytes(body);
  const existing = entries.get(key);
  if (existing) {
    entries.delete(key);
    cachedBytes -= existing.bytes;
  }
  const stored = { body, bytes };
  entries.set(key, stored);
  cachedBytes += bytes;
  evictBeyondBudget([...windowKeys, key]);
  return stored;
}

/** Keeps cached sections of the current course version only; a new contentId drops the rest. */
export function retainCourseVersion(courseId: string, contentId: string): void {
  const prefix = `${courseId}:`;
  for (const key of Array.from(entries.keys())) {
    if (key.startsWith(prefix) && !key.startsWith(`${prefix}${contentId}:`)) {
      cachedBytes -= entries.get(key)?.bytes ?? 0;
      entries.delete(key);
    }
  }
}

export function clearCourseCache(courseId: string): void {
  const prefix = `${courseId}:`;
  for (const key of Array.from(entries.keys())) {
    if (key.startsWith(prefix)) {
      cachedBytes -= entries.get(key)?.bytes ?? 0;
      entries.delete(key);
    }
  }
}

/** Sign-out, account switch and an expired session drop every tab-memory section. */
export function clearReadingCaches(): void {
  entries.clear();
  cachedBytes = 0;
}
