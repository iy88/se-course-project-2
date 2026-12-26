import { ApiError } from "@project2/api-client";
import { queryOptions, useQuery } from "@tanstack/react-query";
import { useEffect } from "react";
import { loadCourseDetail, loadCourseOutline } from "../reading/api";
import { clearCourseCache, retainCourseVersion } from "../reading/section-cache";

export function courseOutlineQueryKey(courseId: string) {
  return ["reading", "outline", courseId] as const;
}

export function courseOutlineQuery(courseId: string) {
  return queryOptions({
    queryKey: courseOutlineQueryKey(courseId),
    queryFn: ({ signal }: { signal: AbortSignal }) => loadCourseOutline(courseId, signal),
    retry: false,
    staleTime: 30_000,
  });
}

export function courseDetailQuery(courseId: string) {
  return queryOptions({
    queryKey: ["reading", "detail", courseId] as const,
    queryFn: ({ signal }: { signal: AbortSignal }) =>
      loadCourseDetail(courseId, signal, { materialScope: "PUBLIC" }),
    retry: false,
    staleTime: 30_000,
  });
}

/** The outline carries the current content version; a changed version drops older tab caches. */
export function useCourseOutline(courseId: string, enabled = true) {
  const query = useQuery({ ...courseOutlineQuery(courseId), enabled });
  useEffect(() => {
    if (query.data) retainCourseVersion(courseId, query.data.contentId);
  }, [courseId, query.data]);
  const gone = query.error instanceof ApiError && query.error.status === 404;
  useEffect(() => {
    // A course that left the online set must not keep prefetched bodies in this tab.
    if (gone) clearCourseCache(courseId);
  }, [courseId, gone]);
  return query;
}

/** The name and intro are a convenience; a failure here never blocks the outline or the body. */
export function useCourseDetail(courseId: string, enabled = true) {
  return useQuery({ ...courseDetailQuery(courseId), enabled });
}
