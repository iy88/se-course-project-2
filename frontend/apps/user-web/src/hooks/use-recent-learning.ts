import { useInfiniteQuery, useQuery } from "@tanstack/react-query";
import { sessionIdentity, useSessionState } from "../session";
import type { CourseOutline } from "../reading/api";
import type { VisitState } from "./use-learning-visit";
import { chapterOf, firstSectionOf } from "../reading/prefetch-budget";
import { api } from "../api";
import { protectedQueryKey, type Identity } from "../identity";
import {
  recentBrowsingQueryKey,
  recentCoursesQueryKey,
  type RecentBrowsingPage,
  type RecentCoursesResponse,
} from "../learning/records";

function readRecentCourses(signal: AbortSignal) {
  return api.request<RecentCoursesResponse>("/me/recent-courses", { signal });
}

function useConfirmedCourse(courseId: string, contentId: string | undefined, enabled: boolean) {
  const identity = sessionIdentity(useSessionState());
  return useQuery({
    queryKey: identity
      ? protectedQueryKey(identity, "course-position", courseId, contentId)
      : ["course-position", "disabled"],
    enabled: Boolean(identity && contentId && enabled),
    staleTime: 0,
    gcTime: 0,
    retry: false,
    refetchOnWindowFocus: false,
    queryFn: async ({ signal }) => {
      const course = (await readRecentCourses(signal)).items.find(
        (item) => item.courseId === courseId,
      );
      // Other tabs can push the course out again. Absence is not proof of a first visit.
      if (!course) throw new Error("Missing confirmed course");
      return course.resumeSection ?? null;
    },
  });
}

// A committed course visit moves this course into the recent four. Never reuse the
// dashboard's pre-visit snapshot. The mobile drawer only observes the same read.
export function useCoursePosition(courseId: string, outline?: CourseOutline, visit?: VisitState) {
  const confirmed =
    visit?.status === "reported" &&
    visit.target.courseId === courseId &&
    visit.target.contentId === outline?.contentId;
  const position = useConfirmedCourse(courseId, outline?.contentId, confirmed);
  const settled = (!visit || confirmed) && position.fetchStatus === "idle";
  const confirmedOutline = settled && position.isSuccess ? outline : undefined;
  const resume =
    confirmedOutline && position.data
      ? chapterOf(confirmedOutline, position.data.sectionId)
      : undefined;
  const failed = settled && position.isError;
  return {
    resume,
    entry: confirmedOutline ? (resume ?? firstSectionOf(confirmedOutline)) : undefined,
    pending: !confirmedOutline && !failed && visit?.status !== "failed",
    failed,
    retry: () => void position.refetch(),
  };
}

export function useRecentCourses(identity: Identity) {
  return useQuery({
    queryKey: [...recentCoursesQueryKey, identity.accountId, identity.session.issuedAt],
    queryFn: ({ signal }) => readRecentCourses(signal),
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
