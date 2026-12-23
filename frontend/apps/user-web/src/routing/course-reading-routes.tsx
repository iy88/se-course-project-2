import {
  courseDetailRoute,
  courseSectionRoute,
  parseCourseReadingPath,
} from "@project2/api-client";
import type { ComponentType } from "react";
import { createRoute } from "@tanstack/react-router";
import { UserNotFound } from "../components/UserNotFound";
import { sessionIdentity, useSessionState } from "../session";
import { requireEntry } from "./guards";
import { rootRoute, RouteFailure } from "./root-route";

export type CourseReading = {
  CoursePage: ComponentType<{ courseId: string }>;
  SectionPage: ComponentType<{ courseId: string; sectionId: string }>;
};

function CourseDetailView({
  courseId,
  CoursePage,
}: {
  courseId: string;
  CoursePage: CourseReading["CoursePage"] | undefined;
}) {
  const identity = sessionIdentity(useSessionState());
  if (!CoursePage || parseCourseReadingPath(`/courses/${courseId}`)?.courseId !== courseId) {
    return <UserNotFound />;
  }
  return identity ? <CoursePage courseId={courseId} /> : null;
}

function createCourseDetailRoute(CoursePage?: CourseReading["CoursePage"]) {
  const details = createRoute({
    getParentRoute: () => rootRoute,
    path: courseDetailRoute,
    staticData: { courseReadingMounted: Boolean(CoursePage) },
    beforeLoad: async ({ context, location }) => {
      if (CoursePage && parseCourseReadingPath(location.pathname)) {
        await requireEntry(context.queryClient, location.pathname, "/dashboard");
      }
    },
    component: () => (
      <CourseDetailView courseId={details.useParams().courseId} CoursePage={CoursePage} />
    ),
    errorComponent: ({ error }) => <RouteFailure error={error} />,
  });
  return details;
}

export function courseReadingRoutes(courseReading?: CourseReading) {
  const details = createCourseDetailRoute(courseReading?.CoursePage);
  if (!courseReading) {
    return [details] as const;
  }
  const { SectionPage } = courseReading;
  const section = createRoute({
    getParentRoute: () => rootRoute,
    path: courseSectionRoute,
    staticData: { courseReadingMounted: true },
    beforeLoad: ({ context, location }) =>
      requireEntry(context.queryClient, location.pathname, "/dashboard"),
    component: () => <SectionPage {...section.useParams()} />,
    errorComponent: ({ error }) => <RouteFailure error={error} />,
  });
  return [details, section] as const;
}
