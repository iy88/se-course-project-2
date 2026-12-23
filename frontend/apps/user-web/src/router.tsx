import type { QueryClient } from "@tanstack/react-query";
import { Outlet, createRoute, createRouter, redirect, useNavigate } from "@tanstack/react-router";
import { CourseWorkbench } from "./features/course-authoring/CourseWorkbench";
import { Discovery } from "./components/Discovery";
import { LoadingScreen } from "./components/StatusPanel";
import { UserNotFound } from "./components/UserNotFound";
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
import { hasFullAccess, targetPath } from "./identity";
import { AccountEntryPage } from "./pages/AccountEntryPage";
import { AccountPage } from "./pages/AccountPage";
import { CoursesPage } from "./pages/CoursesPage";
import { DashboardPage } from "./pages/DashboardPage";
import { FeedbackDetailPage } from "./pages/FeedbackDetailPage";
import { TeacherFeedbackPage } from "./pages/TeacherFeedbackPage";
import { FeedbackListPage } from "./pages/FeedbackListPage";
import { ForbiddenPage } from "./pages/ForbiddenPage";
import { HomePage, QuestionsPage } from "./pages/HomePage";
import { LoginPage, loginNoticeOf } from "./pages/LoginPage";
import { MaintenanceDetailPage } from "./pages/MaintenanceDetailPage";
import { MaintenanceQueuePage } from "./pages/MaintenanceQueuePage";
import { NotificationsPage } from "./pages/NotificationsPage";
import { QualificationPage } from "./pages/QualificationPage";
import { RecentBrowsingPage } from "./pages/RecentBrowsingPage";
import { TeacherActivationPage } from "./pages/TeacherActivationPage";

import { courseReadingRoutes, type CourseReading } from "./routing/course-reading-routes";
import { qaWorkspaceRoutes } from "./routing/qa-routes";
import { requireEntry, requireGuest, requireIdentity } from "./routing/guards";
import { rootRoute, RouteFailure } from "./routing/root-route";
import { semanticNetworkRoute } from "./routing/semantic-network-route";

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

const recentBrowsingRoute = createRoute({
  getParentRoute: () => rootRoute,
  path: "/recent-browsing",
  beforeLoad: async ({ context, location }) => {
    await requireEntry(context.queryClient, location.pathname, "/recent-browsing");
  },
  component: RecentBrowsingPage,
  errorComponent: ({ error }) => <RouteFailure error={error} />,
});

const notificationsRoute = createRoute({
  getParentRoute: () => rootRoute,
  path: "/notifications",
  beforeLoad: async ({ context, location }) => {
    await requireEntry(
      context.queryClient,
      targetPath(location.pathname, location.search),
      "/notifications",
    );
  },
  component: NotificationsPage,
  errorComponent: ({ error }) => <RouteFailure error={error} />,
});

const feedbackRoute = createRoute({
  getParentRoute: () => rootRoute,
  path: "/feedback",
  beforeLoad: async ({ context, location }) => {
    await requireEntry(
      context.queryClient,
      targetPath(location.pathname, location.search),
      "/feedback",
    );
  },
  component: FeedbackListPage,
  errorComponent: ({ error }) => <RouteFailure error={error} />,
});

function FeedbackDetailRouteComponent() {
  const { feedbackId } = feedbackDetailRoute.useParams();
  return <FeedbackDetailPage feedbackId={feedbackId} />;
}

const feedbackDetailRoute = createRoute({
  getParentRoute: () => rootRoute,
  path: "/feedback/$feedbackId",
  beforeLoad: async ({ context, location }) => {
    await requireEntry(
      context.queryClient,
      targetPath(location.pathname, location.search),
      location.pathname,
    );
  },
  component: FeedbackDetailRouteComponent,
  errorComponent: ({ error }) => <RouteFailure error={error} />,
});

const teacherRoute = createRoute({
  getParentRoute: () => rootRoute,
  path: "/teacher",
  component: Outlet,
});

const teacherIndexRoute = createRoute({
  getParentRoute: () => teacherRoute,
  path: "/",
  beforeLoad: async ({ context, location }) => {
    await requireEntry(context.queryClient, location.pathname, "/teacher");
  },
  component: CourseWorkbench,
  errorComponent: ({ error }) => <RouteFailure error={error} />,
});

const teacherFeedbackRoute = createRoute({
  getParentRoute: () => teacherRoute,
  path: "feedback",
  beforeLoad: async ({ context, location }) => {
    await requireEntry(context.queryClient, location.pathname, "/teacher/feedback");
  },
  component: TeacherFeedbackPage,
  errorComponent: ({ error }) => <RouteFailure error={error} />,
});

const maintenanceRoute = createRoute({
  getParentRoute: () => teacherRoute,
  path: "maintenance",
  beforeLoad: async ({ context, location }) => {
    await requireEntry(
      context.queryClient,
      targetPath(location.pathname, location.search),
      "/teacher/maintenance",
    );
  },
  component: MaintenanceQueuePage,
  errorComponent: ({ error }) => <RouteFailure error={error} />,
});

function MaintenanceDetailRouteComponent() {
  const { itemId } = maintenanceDetailRoute.useParams();
  const search = maintenanceDetailRoute.useSearch();
  return <MaintenanceDetailPage itemId={itemId} transferId={search.transferId} />;
}

const maintenanceDetailRoute = createRoute({
  getParentRoute: () => teacherRoute,
  path: "maintenance/$itemId",
  validateSearch: maintenanceDetailSearch,
  beforeLoad: async ({ context, location }) => {
    await requireIdentity(context.queryClient, targetPath(location.pathname, location.search));
  },
  component: MaintenanceDetailRouteComponent,
  errorComponent: ({ error }) => <RouteFailure error={error} />,
});

function maintenanceDetailSearch(search: Record<string, unknown>): { transferId?: string } {
  return typeof search.transferId === "string" ? { transferId: search.transferId } : {};
}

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

export function createAppRouter(queryClient: QueryClient, courseReading?: CourseReading) {
  const routeTree = rootRoute.addChildren([
    homeRoute,
    coursesRoute,
    ...courseReadingRoutes(courseReading),
    questionsRoute,
    ...qaWorkspaceRoutes(),
    loginRoute,
    registrationRoute,
    recoveryRoute,
    invitationRoute,
    qualificationRoute,
    dashboardRoute,
    semanticNetworkRoute,
    recentBrowsingRoute,
    notificationsRoute,
    feedbackRoute,
    feedbackDetailRoute,
    accountRoute,
    teacherRoute.addChildren([
      teacherIndexRoute,
      teacherFeedbackRoute,
      maintenanceRoute,
      maintenanceDetailRoute,
    ]),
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
