import { ApiError, courseHref } from "@project2/api-client";
import { useRouter } from "@tanstack/react-router";
import { useCallback, useEffect, useRef, useState } from "react";
import {
  isPrefetchTooLarge,
  readCourseSection,
  validateCachedSection,
  type CourseSectionBody,
} from "../reading/api";
import {
  clearCourseCache,
  clearReadingCaches,
  getCachedSection,
  storeCachedSection,
} from "../reading/section-cache";

export type SectionReadingState =
  | { status: "loading" }
  | { status: "optimistic"; body: CourseSectionBody }
  | { status: "ready"; body: CourseSectionBody; source: "direct" | "validated" }
  | { status: "removed" }
  | { status: "failed"; error: unknown };

type Options = {
  courseId: string;
  sectionId: string;
  /** Current content version from the outline; unknown while the outline has not settled. */
  contentId: string | undefined;
  /** False until the outline settles, so a cached body is never shown without its version. */
  contentResolved: boolean;
  onReady: (body: CourseSectionBody) => void;
  /** Drops the stale cache and refetches the outline plus the current section. */
  onStaleVersion: () => void;
};

/**
 * C-04 reading state for the current route: a cache hit shows the cached body first and asks the
 * server to revalidate it, an uncached section is read directly. Only a direct success or a 204
 * revalidation reaches `onReady`, which is the single trigger for the access confirmation.
 */
export function useSectionReading(options: Options) {
  const { courseId, sectionId, contentId, contentResolved } = options;
  const router = useRouter();
  const routeKey = `${courseId}:${sectionId}:${contentId ?? ""}:${contentResolved ? "1" : "0"}`;
  const [entry, setEntry] = useState<{ key: string; state: SectionReadingState }>({
    key: routeKey,
    state: { status: "loading" },
  });
  const [attempt, setAttempt] = useState(0);
  const readyRef = useRef(options.onReady);
  const staleRef = useRef(options.onStaleVersion);
  const staleHandled = useRef<string | null>(null);

  useEffect(() => {
    readyRef.current = options.onReady;
    staleRef.current = options.onStaleVersion;
  }, [options.onReady, options.onStaleVersion]);

  const retry = useCallback(() => setAttempt((current) => current + 1), []);

  useEffect(() => {
    if (!contentResolved) return;
    const controller = new AbortController();
    let active = true;
    const isCurrent = () => active && !controller.signal.aborted;
    const setState = (next: SectionReadingState) => setEntry({ key: routeKey, state: next });
    setState({ status: "loading" });

    const fail = (error: unknown) => {
      if (!isCurrent()) return;
      if (error instanceof ApiError && error.status === 401) {
        clearReadingCaches();
        setState({ status: "failed", error });
        void router.navigate({
          to: "/login",
          search: { redirect: courseHref(courseId, sectionId) },
        });
        return;
      }
      if (error instanceof ApiError && error.status === 404) {
        clearCourseCache(courseId);
        setState({ status: "removed" });
        return;
      }
      if (error instanceof ApiError && error.status === 409) {
        // Refresh once per observed version; a repeated conflict on the same version stays failed.
        const stamp = contentId ?? "";
        if (staleHandled.current === stamp) {
          setState({ status: "failed", error });
          return;
        }
        staleHandled.current = stamp;
        clearCourseCache(courseId);
        staleRef.current();
        return;
      }
      setState({ status: "failed", error });
    };

    const read = async () => {
      const cached = contentId ? getCachedSection(courseId, contentId, sectionId) : undefined;
      if (cached && contentId) {
        setState({ status: "optimistic", body: cached.body });
        try {
          await validateCachedSection(courseId, sectionId, contentId, controller.signal);
          if (!isCurrent()) return;
          setState({ status: "ready", body: cached.body, source: "validated" });
          readyRef.current(cached.body);
        } catch (error) {
          if (!controller.signal.aborted) fail(error);
        }
        return;
      }
      try {
        const body = await readCourseSection(courseId, sectionId, { signal: controller.signal });
        if (isPrefetchTooLarge(body)) {
          // A direct read never asks for a byte budget, so a control response cannot be rendered.
          if (isCurrent()) setState({ status: "failed", error: new Error("SECTION_UNREADABLE") });
          return;
        }
        if (!isCurrent()) return;
        storeCachedSection(body);
        setState({ status: "ready", body, source: "direct" });
        readyRef.current(body);
      } catch (error) {
        if (!controller.signal.aborted) fail(error);
      }
    };

    void read();
    return () => {
      active = false;
      controller.abort();
    };
  }, [courseId, sectionId, contentId, contentResolved, attempt, router, routeKey]);

  const state: SectionReadingState = entry.key === routeKey ? entry.state : { status: "loading" };
  return { state, retry };
}
