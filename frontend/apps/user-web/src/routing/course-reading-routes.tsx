import {
  courseDetailRoute,
  courseHref,
  courseSectionRoute,
  parseCourseReadingPath,
} from "@project2/api-client";
import type { ComponentType } from "react";
import { createRoute, redirect } from "@tanstack/react-router";
import { UserNotFound } from "../components/UserNotFound";
import { canEnter, identityQuery } from "../identity";
import { ForbiddenPage } from "../pages/ForbiddenPage";
import { useSessionState } from "../session";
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
  const session = useSessionState();
  if (parseCourseReadingPath(`/courses/${courseId}`)?.courseId !== courseId) {
    return <UserNotFound />;
  }
  // AppShell owns the loading and retry states for the protected route.
  if (session.status !== "ready") {
    return null;
  }
  if (session.identity === null) {
    return (
      <ForbiddenPage
        variant="course"
        loginRedirect={CoursePage ? courseHref(courseId) : undefined}
      />
    );
  }
  if (!CoursePage) {
    return <UserNotFound />;
  }
  return <CoursePage courseId={courseId} />;
}

function createCourseDetailRoute(CoursePage?: CourseReading["CoursePage"]) {
  const details = createRoute({
    getParentRoute: () => rootRoute,
    path: courseDetailRoute,
    staticData: { courseReadingMounted: Boolean(CoursePage) },
    beforeLoad: async ({ context, location }) => {
      if (!parseCourseReadingPath(location.pathname)) {
        return;
      }
      const identity = await context.queryClient.ensureQueryData(identityQuery);
      if (identity && !canEnter(identity, "/dashboard")) {
        throw redirect({ to: "/forbidden" });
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
