import { useInfiniteQuery, useQuery } from "@tanstack/react-query";
import { sessionIdentity, useSessionState } from "../session";
import type { CourseOutline } from "../reading/api";
import { chapterOf } from "../reading/prefetch-budget";
import { api } from "../api";
import type { Identity } from "../identity";
import {
  recentBrowsingQueryKey,
  recentCoursesQueryKey,
  type RecentBrowsingPage,
  type RecentCoursesResponse,
} from "../learning/records";

export function useCoursePosition(courseId: string, outline?: CourseOutline) {
  const identity = sessionIdentity(useSessionState());
  const recent = useRecentCourses(outline ? identity : null);
  const resume = recent.data?.items.find((course) => course.courseId === courseId)?.resumeSection;
  return outline && resume ? chapterOf(outline, resume.sectionId) : undefined;
}

export function useRecentCourses(identity: Identity | null) {
  return useQuery({
    queryKey: [...recentCoursesQueryKey, identity?.accountId, identity?.session.issuedAt],
    enabled: Boolean(identity),
    queryFn: ({ signal }) => api.request<RecentCoursesResponse>("/me/recent-courses", { signal }),
    staleTime: 0,
    refetchOnMount: true,
  });
}

export function useRecentBrowsing(identity: Identity, limit: number) {
  return useInfiniteQuery({
    queryKey: [...recentBrowsingQueryKey, identity.accountId, identity.session.issuedAt, limit],
    queryFn: ({ pageParam, signal }) =>
      api.request<RecentBrowsingPage>("/me/recent-browsing", {
        query: { limit, ...(pageParam ? { cursor: pageParam } : {}) },
        signal,
      }),
    initialPageParam: undefined as string | undefined,
    getNextPageParam: (lastPage) => lastPage.nextCursor ?? undefined,
    staleTime: 0,
    refetchOnMount: true,
  });
}
