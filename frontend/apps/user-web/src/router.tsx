import { useQueryClient, type QueryClient } from "@tanstack/react-query";
import {
  createRootRouteWithContext,
  createRoute,
  createRouter,
  redirect,
  useRouter,
} from "@tanstack/react-router";
import { AppShell } from "./AppShell";
import { IdentityFailure } from "./components/IdentityFailure";
import { LoadingScreen } from "./components/StatusPanel";
import { canEnter, entryPathOf, identityQuery, type Identity } from "./identity";
import { AccountEntryPage } from "./pages/AccountEntryPage";
import { QualificationPage } from "./pages/QualificationPage";
import { AccountPage } from "./pages/AccountPage";
import { DashboardPage } from "./pages/DashboardPage";
import { CoursesPage } from "./pages/CoursesPage";
import { HomePage } from "./pages/HomePage";
import { LoginPage, loginNoticeOf } from "./pages/LoginPage";
import { PendingPage } from "./pages/PendingPage";
import { TeacherPage } from "./pages/TeacherPage";
import { TeacherActivationPage } from "./pages/TeacherActivationPage";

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
  validateSearch: (search: Record<string, unknown>): { category?: string; q?: string } => ({
    category: typeof search.category === "string" ? search.category : undefined,
    q: typeof search.q === "string" ? search.q.trim() || undefined : undefined,
  }),
  component: CourseResults,
});

function CourseResults() {
  const search = coursesRoute.useSearch();
  return <CoursesPage category={search.category} q={search.q} />;
}

const questionsRoute = createRoute({
  getParentRoute: () => rootRoute,
  path: "/questions",
  component: () => (
    <section className="page">
      <h1>课程问答</h1>
      <p className="section-empty">课程问答暂未开放。</p>
    </section>
  ),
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
  component: LoginRouteComponent,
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
  component: () => (
    <AccountEntryPage mode="register" redirectTo={registrationRoute.useSearch().redirect} />
  ),
});
const recoveryRoute = createRoute({
  getParentRoute: () => rootRoute,
  path: "/forgot-password",
  validateSearch: redirectSearch,
  component: () => (
    <AccountEntryPage mode="recover" redirectTo={recoveryRoute.useSearch().redirect} />
  ),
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
    const identity = await requireIdentity(context.queryClient, location.pathname);
    if (!canEnter(identity, "/teacher-qualification-applications"))
      throw redirect({ to: entryPathOf(identity) });
  },
  component: QualificationPage,
  errorComponent: ({ error }) => <RouteFailure error={error} />,
});

const dashboardRoute = createRoute({
  getParentRoute: () => rootRoute,
  path: "/dashboard",
  beforeLoad: async ({ context, location }) => {
    const identity = await requireIdentity(context.queryClient, location.pathname);
    if (!canEnter(identity, "/dashboard")) {
      throw redirect({ to: entryPathOf(identity) });
    }
  },
  component: DashboardPage,
  errorComponent: ({ error }) => <RouteFailure error={error} />,
});

const accountRoute = createRoute({
  getParentRoute: () => rootRoute,
  path: "/account",
  beforeLoad: async ({ context, location }) => {
    const identity = await requireIdentity(context.queryClient, location.pathname);
    if (!canEnter(identity, "/account")) {
      throw redirect({ to: entryPathOf(identity) });
    }
    return { identity };
  },
  component: AccountPage,
  errorComponent: ({ error }) => <RouteFailure error={error} />,
});

const teacherRoute = createRoute({
  getParentRoute: () => rootRoute,
  path: "/teacher",
  beforeLoad: async ({ context, location }) => {
    const identity = await requireIdentity(context.queryClient, location.pathname);
    if (!canEnter(identity, "/teacher")) {
      throw redirect({ to: entryPathOf(identity) });
    }
    return { identity };
  },
  component: TeacherPage,
  errorComponent: ({ error }) => <RouteFailure error={error} />,
});

const pendingRoute = createRoute({
  getParentRoute: () => rootRoute,
  path: "/pending",
  beforeLoad: async ({ context, location }) => {
    const identity = await requireIdentity(context.queryClient, location.pathname);
    return { identity };
  },
  component: PendingPage,
  errorComponent: ({ error }) => <RouteFailure error={error} />,
});

export function createAppRouter(queryClient: QueryClient) {
  const routeTree = rootRoute.addChildren([
    homeRoute,
    coursesRoute,
    questionsRoute,
    loginRoute,
    registrationRoute,
    recoveryRoute,
    invitationRoute,
    qualificationRoute,
    dashboardRoute,
    accountRoute,
    teacherRoute,
    pendingRoute,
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
