import { useInfiniteQuery, useQuery } from "@tanstack/react-query";
import { api } from "../api";
import type { Identity } from "../identity";
import {
  recentBrowsingQueryKey,
  recentCoursesQueryKey,
  type RecentBrowsingPage,
  type RecentCoursesResponse,
} from "../learning/records";

export function useRecentCourses(identity: Identity) {
  return useQuery({
    queryKey: [...recentCoursesQueryKey, identity.accountId, identity.session.issuedAt],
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
