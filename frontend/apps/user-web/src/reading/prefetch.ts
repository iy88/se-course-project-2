import { isPrefetchTooLarge, readCourseSection } from "./api";
import { PREFETCH_BUDGET_BYTES, type OutlineEntry } from "./prefetch-budget";
import { getCachedSection, storeCachedSection } from "./section-cache";

export type PrefetchOutcome = "cached" | "stored" | "too_large" | "failed" | "skipped";

export type PrefetchResult = {
  sectionId: string;
  outcome: PrefetchOutcome;
  bytes?: number;
  requiredBytes?: number;
};

type PrefetchOptions = {
  courseId: string;
  contentId: string;
  candidates: readonly OutlineEntry[];
  windowKeys: readonly string[];
  signal: AbortSignal;
};

type PassStep = { result: PrefetchResult; usedBytes: number; stop?: boolean };

/**
 * One prefetch pass over the neighbours of the current section. Requests run one at a time with
 * the remaining budget, successful bodies deduct their reported `prefetchBytes`, and a
 * `TOO_LARGE` control response keeps the budget untouched while marking the section unavailable.
 * This never reports a visit, requests a file or asks for a signature.
 */
export async function prefetchSections(options: PrefetchOptions): Promise<PrefetchResult[]> {
  const results: PrefetchResult[] = [];
  let remaining = PREFETCH_BUDGET_BYTES;

  for (const entry of options.candidates) {
    if (options.signal.aborted) break;
    const cached = getCachedSection(options.courseId, options.contentId, entry.sectionId);
    if (cached) {
      results.push({ sectionId: entry.sectionId, outcome: "cached", bytes: cached.bytes });
      continue;
    }
    if (remaining <= 0) {
      results.push({ sectionId: entry.sectionId, outcome: "skipped" });
      continue;
    }
    const step = await requestNeighbour(options, entry, remaining);
    results.push(step.result);
    remaining -= step.usedBytes;
    if (step.stop) break;
  }
  return results;
}

async function requestNeighbour(
  options: PrefetchOptions,
  entry: OutlineEntry,
  remaining: number,
): Promise<PassStep> {
  try {
    const body = await readCourseSection(options.courseId, entry.sectionId, {
      maxBytes: remaining,
      signal: options.signal,
    });
    if (isPrefetchTooLarge(body)) {
      return {
        result: {
          sectionId: entry.sectionId,
          outcome: "too_large",
          requiredBytes: body.requiredBytes,
        },
        usedBytes: 0,
      };
    }
    const bytes = body.prefetchBytes ?? 0;
    storeCachedSection(body, options.windowKeys);
    return { result: { sectionId: entry.sectionId, outcome: "stored", bytes }, usedBytes: bytes };
  } catch {
    if (options.signal.aborted)
      return {
        result: { sectionId: entry.sectionId, outcome: "failed" },
        usedBytes: 0,
        stop: true,
      };
    // A refused or unavailable neighbour ends the pass; the current section stays readable.
    return {
      result: { sectionId: entry.sectionId, outcome: "failed" },
      usedBytes: 0,
      stop: true,
    };
  }
}
