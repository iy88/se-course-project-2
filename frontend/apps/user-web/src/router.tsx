import {
  courseDetailRoute,
  courseHref,
  courseSectionRoute,
  parseCourseReadingPath,
} from "@project2/api-client";
import type { ComponentType } from "react";
import { NotFoundPage } from "@project2/ui/not-found-page";
import { useQueryClient, type QueryClient } from "@tanstack/react-query";
import {
  createRootRouteWithContext,
  createRoute,
  createRouter,
  Link,
  redirect,
  useNavigate,
  useRouter,
} from "@tanstack/react-router";
import { AppShell } from "./AppShell";
import { IdentityFailure } from "./components/IdentityFailure";
import { LoadingScreen } from "./components/StatusPanel";
import { canEnter, hasFullAccess, identityQuery, type Identity } from "./identity";
import { AccountEntryPage } from "./pages/AccountEntryPage";
import { QualificationPage } from "./pages/QualificationPage";
import { AccountPage } from "./pages/AccountPage";
import { DashboardPage } from "./pages/DashboardPage";
import { Discovery } from "./components/Discovery";
import { CoursesPage } from "./pages/CoursesPage";
import { ForbiddenPage } from "./pages/ForbiddenPage";
import { HomePage, QuestionsPage } from "./pages/HomePage";
import { LoginPage, loginNoticeOf } from "./pages/LoginPage";
import { TeacherPage } from "./pages/TeacherPage";
import { TeacherActivationPage } from "./pages/TeacherActivationPage";
import {
  CourseDraftEditor,
  isDraftTab,
  type DraftTab,
} from "./features/course-authoring/CourseDraftEditor";
import {
  SectionWorkspaceIndex,
  SectionWorkspaceLayout,
  SectionWorkspaceSection,
} from "./features/course-authoring/SectionWorkspace";
import { useSessionState } from "./session";

type RouterContext = { queryClient: QueryClient };

/**
 * Waits for the identity check and only then lets a guarded route render. An anonymous visitor is
 * sent to the sign-in page with the requested in-app target; a failing check throws so the route
 * shows its retry state instead of guarded content.
 */
async function requireIdentity(queryClient: QueryClient, pathname: string): Promise<Identity> {
  const identity = await queryClient.ensureQueryData(identityQuery);
  if (!identity) {
    throw redirect({ to: "/login", search: { redirect: pathname } });
  }
  return identity;
}

async function requireGuest(queryClient: QueryClient): Promise<void> {
  const identity = await queryClient.ensureQueryData(identityQuery);
  if (identity) {
    throw redirect({ to: "/" });
  }
}

async function requireEntry(
  queryClient: QueryClient,
  target: string,
  path: Parameters<typeof canEnter>[1],
): Promise<Identity> {
  const identity = await requireIdentity(queryClient, target);
  if (!canEnter(identity, path)) {
    throw redirect({ to: "/forbidden" });
  }
  return identity;
}

/** Route-level fallback for a failed guard; the shell owns the identity check itself. */
function RouteFailure({ error }: { error: unknown }) {
  const router = useRouter();
  const queryClient = useQueryClient();
  return (
    <IdentityFailure
      error={error}
      onRetry={() => {
        void queryClient
          .resetQueries({ queryKey: identityQuery.queryKey })
          .then(() => router.invalidate())
          .catch(() => undefined);
      }}
    />
  );
}

const rootRoute = createRootRouteWithContext<RouterContext>()({
  component: AppShell,
  errorComponent: ({ error }) => <RouteFailure error={error} />,
});

const homeRoute = createRoute({
  getParentRoute: () => rootRoute,
  path: "/",
  component: HomePage,
});

const coursesRoute = createRoute({
  getParentRoute: () => rootRoute,
  path: "/courses",
  validateSearch: (
    search: Record<string, unknown>,
  ): { category?: string; keyword?: string; tagIds?: string[] } => ({
    category: typeof search.category === "string" ? search.category : undefined,
    keyword:
      typeof search.keyword === "string" && search.keyword !== "" ? search.keyword : undefined,
    tagIds: Array.isArray(search.tagIds)
      ? search.tagIds.filter((value): value is string => typeof value === "string")
      : typeof search.tagIds === "string"
        ? [search.tagIds]
        : undefined,
  }),
  component: CourseResults,
});

function CourseResults() {
  const search = coursesRoute.useSearch();
  return (
    <CoursesPage
      category={search.category}
      keyword={search.keyword ?? ""}
      tagIds={search.tagIds ?? []}
    />
  );
}

const questionsRoute = createRoute({
  getParentRoute: () => rootRoute,
  path: "/questions",
  component: QuestionsPage,
});

const loginRoute = createRoute({
  getParentRoute: () => rootRoute,
  path: "/login",
  validateSearch: (
    search: Record<string, unknown>,
  ): { redirect?: string; notice?: ReturnType<typeof loginNoticeOf> } => ({
    redirect: redirectSearch(search).redirect,
    notice: loginNoticeOf(search.notice),
  }),
  beforeLoad: async ({ context }) => requireGuest(context.queryClient),
  component: LoginRouteComponent,
  errorComponent: ({ error }) => <RouteFailure error={error} />,
});

function LoginRouteComponent() {
  const search = loginRoute.useSearch();
  return <LoginPage redirectTo={search.redirect} notice={search.notice} />;
}

function redirectSearch(search: Record<string, unknown>): { redirect?: string } {
  return { redirect: typeof search.redirect === "string" ? search.redirect : undefined };
}

const registrationRoute = createRoute({
  getParentRoute: () => rootRoute,
  path: "/register",
  validateSearch: redirectSearch,
  beforeLoad: async ({ context }) => requireGuest(context.queryClient),
  component: () => (
    <AccountEntryPage mode="register" redirectTo={registrationRoute.useSearch().redirect} />
  ),
  errorComponent: ({ error }) => <RouteFailure error={error} />,
});
const recoveryRoute = createRoute({
  getParentRoute: () => rootRoute,
  path: "/forgot-password",
  validateSearch: redirectSearch,
  beforeLoad: async ({ context }) => requireGuest(context.queryClient),
  component: () => (
    <AccountEntryPage mode="recover" redirectTo={recoveryRoute.useSearch().redirect} />
  ),
  errorComponent: ({ error }) => <RouteFailure error={error} />,
});
const invitationRoute = createRoute({
  getParentRoute: () => rootRoute,
  path: "/activate",
  validateSearch: (search: Record<string, unknown>): { token?: string } => ({
    token: typeof search.token === "string" ? search.token : undefined,
  }),
  component: InvitationRouteComponent,
});

function InvitationRouteComponent() {
  return <TeacherActivationPage incomingToken={invitationRoute.useSearch().token} />;
}

const qualificationRoute = createRoute({
  getParentRoute: () => rootRoute,
  path: "/teacher-qualification-applications",
  beforeLoad: async ({ context, location }) => {
    await requireEntry(
      context.queryClient,
      location.pathname,
      "/teacher-qualification-applications",
    );
  },
  component: QualificationPage,
  errorComponent: ({ error }) => <RouteFailure error={error} />,
});

const dashboardRoute = createRoute({
  getParentRoute: () => rootRoute,
  path: "/dashboard",
  beforeLoad: async ({ context, location }) => {
    await requireEntry(context.queryClient, location.pathname, "/dashboard");
  },
  component: () => <DashboardPage discovery={<Discovery />} />,
  errorComponent: ({ error }) => <RouteFailure error={error} />,
});

const accountRoute = createRoute({
  getParentRoute: () => rootRoute,
  path: "/account",
  beforeLoad: async ({ context, location }) => {
    const identity = await requireIdentity(context.queryClient, location.pathname);
    return { identity };
  },
  component: AccountPage,
  errorComponent: ({ error }) => <RouteFailure error={error} />,
});

const teacherRoute = createRoute({
  getParentRoute: () => rootRoute,
  path: "/teacher",
  beforeLoad: async ({ context, location }) => {
    return { identity: await requireEntry(context.queryClient, location.pathname, "/teacher") };
  },
  component: TeacherPage,
  errorComponent: ({ error }) => <RouteFailure error={error} />,
});

function draftTabSearch(search: Record<string, unknown>): { tab?: DraftTab } {
  return isDraftTab(search.tab) ? { tab: search.tab } : {};
}

function TeacherCourseRouteComponent() {
  const { courseId } = teacherCourseRoute.useParams();
  const search = teacherCourseRoute.useSearch();
  const navigate = useNavigate();
  return (
    <section className="page">
      <header className="page-head">
        <h1>教师工作区</h1>
        <p className="lead">维护课程设置、目录结构与审核发布。</p>
      </header>
      <CourseDraftEditor
        courseId={courseId}
        tab={search.tab ?? "metadata"}
        onTabChange={(tab) =>
          void navigate({
            to: "/teacher/courses/$courseId",
            params: { courseId },
            search: { tab },
            replace: true,
          })
        }
        onBack={() => void navigate({ to: "/teacher" })}
      />
    </section>
  );
}

const teacherCourseRoute = createRoute({
  getParentRoute: () => rootRoute,
  path: "/teacher/courses/$courseId",
  validateSearch: draftTabSearch,
  beforeLoad: async ({ context, location }) => ({
    identity: await requireEntry(context.queryClient, location.pathname, location.pathname),
  }),
  component: TeacherCourseRouteComponent,
  errorComponent: ({ error }) => <RouteFailure error={error} />,
});

function TeacherSectionsLayoutRoute() {
  const { courseId } = teacherSectionsRoute.useParams();
  return <SectionWorkspaceLayout courseId={courseId} />;
}

const teacherSectionsRoute = createRoute({
  getParentRoute: () => rootRoute,
  path: "/teacher/courses/$courseId/sections",
  beforeLoad: async ({ context, location }) => ({
    identity: await requireEntry(context.queryClient, location.pathname, location.pathname),
  }),
  component: TeacherSectionsLayoutRoute,
  errorComponent: ({ error }) => <RouteFailure error={error} />,
});

const teacherSectionsIndexRoute = createRoute({
  getParentRoute: () => teacherSectionsRoute,
  path: "/",
  component: SectionWorkspaceIndex,
});

function TeacherSectionRouteComponent() {
  const { sectionId } = teacherSectionRoute.useParams();
  return <SectionWorkspaceSection sectionId={sectionId} />;
}

const teacherSectionRoute = createRoute({
  getParentRoute: () => teacherSectionsRoute,
  path: "$sectionId",
  beforeLoad: async ({ context, location }) => ({
    identity: await requireEntry(context.queryClient, location.pathname, location.pathname),
  }),
  component: TeacherSectionRouteComponent,
  errorComponent: ({ error }) => <RouteFailure error={error} />,
});

const teacherSectionsWithChildren = teacherSectionsRoute.addChildren([
  teacherSectionsIndexRoute,
  teacherSectionRoute,
]);

const forbiddenRoute = createRoute({
  getParentRoute: () => rootRoute,
  path: "/forbidden",
  beforeLoad: async ({ context, location }) => {
    const identity = await requireIdentity(context.queryClient, location.pathname);
    if (hasFullAccess(identity)) {
      throw redirect({ to: "/" });
    }
  },
  component: ForbiddenPage,
  errorComponent: ({ error }) => <RouteFailure error={error} />,
});

const fallbackRoute = createRoute({
  getParentRoute: () => rootRoute,
  path: "/$",
  component: UserNotFound,
});

type CourseReading = {
  CoursePage: ComponentType<{ courseId: string }>;
  SectionPage: ComponentType<{ courseId: string; sectionId: string }>;
};

function UserNotFound() {
  return (
    <NotFoundPage>
      <Link to="/" className="not-found-link">
        返回
      </Link>
    </NotFoundPage>
  );
}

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

function courseReadingRoutes(courseReading?: CourseReading) {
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

export function createAppRouter(queryClient: QueryClient, courseReading?: CourseReading) {
  const routeTree = rootRoute.addChildren([
    homeRoute,
    coursesRoute,
    ...courseReadingRoutes(courseReading),
    questionsRoute,
    loginRoute,
    registrationRoute,
    recoveryRoute,
    invitationRoute,
    qualificationRoute,
    dashboardRoute,
    accountRoute,
    teacherRoute,
    teacherCourseRoute,
    teacherSectionsWithChildren,
    forbiddenRoute,
    fallbackRoute,
  ]);
  return createRouter({
    routeTree,
    context: { queryClient },
    defaultPreload: false,
    defaultPendingComponent: () => <LoadingScreen label="正在确认登录状态…" />,
  });
}

export type AppRouter = ReturnType<typeof createAppRouter>;

declare module "@tanstack/react-router" {
  interface Register {
    router: AppRouter;
  }
}
