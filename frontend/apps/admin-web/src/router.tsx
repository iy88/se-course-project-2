import { MaterialDetailPage } from "./pages/MaterialDetailPage";
import { NavigationIcon } from "@project2/ui/shell";
import { adminFeaturePaths } from "@project2/api-client";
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
  type ErrorComponentProps,
} from "@tanstack/react-router";
import { AppShell } from "./AppShell";
import { IdentityFailure } from "./components/IdentityFailure";
import { LoadingScreen } from "./components/StatusPanel";
import { identityQuery, identityQueryKey, isAdministrator, type Identity } from "./identity";
import { AdminActivationPage } from "./pages/AdminActivationPage";
import { AccountPage } from "./pages/AccountPage";
import { AccountDetailPage } from "./pages/AccountDetailPage";
import { AccountsPage } from "./pages/AccountsPage";
import { ApplicationDetailPage } from "./pages/ApplicationDetailPage";
import { ApplicationsPage } from "./pages/ApplicationsPage";
import { ForbiddenPage } from "./pages/ForbiddenPage";
import { InviteTeacherPage } from "./pages/InviteTeacherPage";
import { FeedbackPage } from "./pages/FeedbackPage";
import { CourseAdminPage } from "./pages/CourseAdminPage";
import { MaintenanceDetailPage } from "./pages/MaintenanceDetailPage";
import { PasswordRecoveryPage } from "./pages/PasswordRecoveryPage";
import { SignInPage } from "./pages/SignInPage";
import {
  parseAccountSearch,
  parseApplicationSearch,
  parseCourseAdminSearch,
  parseInvitationSearch,
  targetOf,
} from "./search";

type RouterContext = { queryClient: QueryClient };

/**
 * Waits for the identity check before a management route renders. An anonymous visitor is sent to
 * the sign-in page with the requested in-app target, filters included; a signed-in non-administrator
 * is sent to the refusal page, so no management view is ever rendered for that session.
 */
async function requireAdministrator(queryClient: QueryClient, target: string): Promise<Identity> {
  const identity = await queryClient.ensureQueryData(identityQuery);
  if (!identity) {
    throw redirect({ to: "/sign-in", search: { redirect: target } });
  }
  if (!isAdministrator(identity)) {
    throw redirect({ to: "/forbidden" });
  }
  return identity;
}

async function requireGuest(queryClient: QueryClient): Promise<void> {
  const identity = await queryClient.ensureQueryData(identityQuery);
  if (identity) {
    throw redirect({ to: "/" });
  }
}

function RouteFailure({ error }: ErrorComponentProps) {
  const router = useRouter();
  const queryClient = useQueryClient();
  return (
    <IdentityFailure
      error={error}
      onRetry={() => {
        void queryClient
          .resetQueries({ queryKey: identityQueryKey })
          .then(() => router.invalidate())
          .catch(() => undefined);
      }}
    />
  );
}

const rootRoute = createRootRouteWithContext<RouterContext>()({
  component: AppShell,
  errorComponent: RouteFailure,
});

const indexRoute = createRoute({
  getParentRoute: () => rootRoute,
  path: "/",
  beforeLoad: async ({ context }) => {
    const identity = await context.queryClient.ensureQueryData(identityQuery);
    if (!identity) {
      throw redirect({ to: "/sign-in", search: { redirect: "/" } });
    }
    if (!isAdministrator(identity)) {
      throw redirect({ to: "/forbidden" });
    }
    throw redirect({ to: "/accounts", search: { page: 1, size: 20 } });
  },
});

function signInSearch(search: Record<string, unknown>): { redirect?: string } {
  return { redirect: typeof search.redirect === "string" ? search.redirect : undefined };
}

function SignInRoute() {
  const search = signInRoute.useSearch();
  return <SignInPage redirectTo={search.redirect} />;
}

const signInRoute = createRoute({
  getParentRoute: () => rootRoute,
  path: "/sign-in",
  validateSearch: signInSearch,
  beforeLoad: async ({ context }) => requireGuest(context.queryClient),
  component: SignInRoute,
  errorComponent: RouteFailure,
});

function PasswordRecoveryRoute() {
  const search = passwordRecoveryRoute.useSearch();
  return <PasswordRecoveryPage redirectTo={search.redirect} />;
}

const passwordRecoveryRoute = createRoute({
  getParentRoute: () => rootRoute,
  path: "/forgot-password",
  validateSearch: signInSearch,
  beforeLoad: async ({ context }) => requireGuest(context.queryClient),
  component: PasswordRecoveryRoute,
  errorComponent: RouteFailure,
});

function ActivationRoute() {
  const { token } = activationRoute.useSearch();
  return <AdminActivationPage incomingToken={token} />;
}

const activationRoute = createRoute({
  getParentRoute: () => rootRoute,
  path: "/activate",
  validateSearch: (search: Record<string, unknown>): { token?: string } =>
    typeof search.token === "string" ? { token: search.token } : {},
  component: ActivationRoute,
});

const forbiddenRoute = createRoute({
  getParentRoute: () => rootRoute,
  path: "/forbidden",
  beforeLoad: async ({ context, location }) => {
    const identity = await context.queryClient.ensureQueryData(identityQuery);
    if (!identity) {
      throw redirect({ to: "/sign-in", search: { redirect: location.pathname } });
    }
    if (isAdministrator(identity)) {
      throw redirect({ to: "/" });
    }
  },
  component: ForbiddenPage,
  errorComponent: RouteFailure,
});

const accountRoute = createRoute({
  getParentRoute: () => rootRoute,
  path: "/account",
  beforeLoad: async ({ context, location }) => {
    await requireAdministrator(context.queryClient, targetOf(location.pathname, location.search));
  },
  component: AccountPage,
  errorComponent: RouteFailure,
});

function AccountsRoute() {
  return <AccountsPage search={accountsRoute.useSearch()} />;
}

const accountsRoute = createRoute({
  getParentRoute: () => rootRoute,
  path: "/accounts",
  validateSearch: parseAccountSearch,
  beforeLoad: async ({ context, location }) => {
    await requireAdministrator(context.queryClient, targetOf(location.pathname, location.search));
  },
  component: AccountsRoute,
  errorComponent: RouteFailure,
});

function AccountDetailRoute() {
  const { accountId } = accountDetailRoute.useParams();
  return <AccountDetailPage accountId={accountId} />;
}

const accountDetailRoute = createRoute({
  getParentRoute: () => rootRoute,
  path: "/accounts/$accountId",
  beforeLoad: async ({ context, location }) => {
    await requireAdministrator(context.queryClient, targetOf(location.pathname, location.search));
  },
  component: AccountDetailRoute,
  errorComponent: RouteFailure,
});

function ApplicationsRoute() {
  return <ApplicationsPage search={applicationsRoute.useSearch()} />;
}

const applicationsRoute = createRoute({
  getParentRoute: () => rootRoute,
  path: "/teacher-applications",
  validateSearch: parseApplicationSearch,
  beforeLoad: async ({ context, location }) => {
    await requireAdministrator(context.queryClient, targetOf(location.pathname, location.search));
  },
  component: ApplicationsRoute,
  errorComponent: RouteFailure,
});

function ApplicationDetailRoute() {
  const { applicationId } = applicationDetailRoute.useParams();
  return <ApplicationDetailPage applicationId={applicationId} />;
}

const applicationDetailRoute = createRoute({
  getParentRoute: () => rootRoute,
  path: "/teacher-applications/$applicationId",
  beforeLoad: async ({ context, location }) => {
    await requireAdministrator(context.queryClient, targetOf(location.pathname, location.search));
  },
  component: ApplicationDetailRoute,
  errorComponent: RouteFailure,
});

function InviteTeacherRoute() {
  return <InviteTeacherPage search={inviteTeacherRoute.useSearch()} />;
}

const inviteTeacherRoute = createRoute({
  getParentRoute: () => rootRoute,
  path: "/invite-teacher",
  validateSearch: parseInvitationSearch,
  beforeLoad: async ({ context, location }) => {
    await requireAdministrator(context.queryClient, targetOf(location.pathname, location.search));
  },
  component: InviteTeacherRoute,
  errorComponent: RouteFailure,
});

function FeedbackDetailRoute() {
  const { feedbackId } = feedbackDetailRoute.useParams();
  return <FeedbackPage feedbackId={feedbackId} />;
}

const feedbackDetailRoute = createRoute({
  getParentRoute: () => rootRoute,
  path: "/feedback/$feedbackId",
  beforeLoad: async ({ context, location }) => {
    await requireAdministrator(context.queryClient, targetOf(location.pathname, location.search));
  },
  component: FeedbackDetailRoute,
  errorComponent: RouteFailure,
});

function MaintenanceDetailRoute() {
  const { itemId } = maintenanceDetailRoute.useParams();
  const search = maintenanceDetailRoute.useSearch();
  return <MaintenanceDetailPage itemId={itemId} transferId={search.transferId} />;
}

const maintenanceDetailRoute = createRoute({
  getParentRoute: () => rootRoute,
  path: "/maintenance/$itemId",
  validateSearch: (search: Record<string, unknown>): { transferId?: string } =>
    typeof search.transferId === "string" ? { transferId: search.transferId } : {},
  beforeLoad: async ({ context, location }) => {
    await requireAdministrator(context.queryClient, targetOf(location.pathname, location.search));
  },
  component: MaintenanceDetailRoute,
  errorComponent: RouteFailure,
});

function CourseAdminRoute() {
  const search = courseAdminRoute.useSearch();
  const navigate = useNavigate();
  return (
    <CourseAdminPage
      search={search}
      onChange={(next, replace) => void navigate({ to: "/courses", search: next, replace })}
    />
  );
}

const courseAdminRoute = createRoute({
  getParentRoute: () => rootRoute,
  path: "/courses",
  validateSearch: parseCourseAdminSearch,
  beforeLoad: async ({ context, location }) => {
    await requireAdministrator(context.queryClient, targetOf(location.pathname, location.search));
  },
  component: CourseAdminRoute,
  errorComponent: RouteFailure,
});

const materialDetailRoute = createRoute({
  getParentRoute: () => rootRoute,
  path: "/materials/$materialId",
  beforeLoad: ({ context, location }) =>
    requireAdministrator(context.queryClient, targetOf(location.pathname, location.search)),
  component: MaterialDetailPage,
  errorComponent: RouteFailure,
});

const fallbackRoute = createRoute({
  getParentRoute: () => rootRoute,
  path: "/$",
  component: () => (
    <NotFoundPage>
      <Link to="/" className="back-link" aria-label="返回" title="返回">
        <NavigationIcon name="back" />
      </Link>
    </NotFoundPage>
  ),
});

type AdminFeaturePages = Partial<Record<(typeof adminFeaturePaths)[number], ComponentType>>;

function createAdminFeatureRoutes(pages: AdminFeaturePages) {
  return adminFeaturePaths.flatMap((path) => {
    if (path === "/courses") return [];
    const Page = pages[path];
    return Page
      ? [
          createRoute({
            getParentRoute: () => rootRoute,
            path,
            beforeLoad: ({ context, location }) =>
              requireAdministrator(
                context.queryClient,
                targetOf(location.pathname, location.search),
              ),
            component: () => <Page />,
            errorComponent: RouteFailure,
          }),
        ]
      : [];
  });
}

export function createAppRouter(queryClient: QueryClient, pages: AdminFeaturePages = {}) {
  const routeTree = rootRoute.addChildren([
    indexRoute,
    signInRoute,
    passwordRecoveryRoute,
    activationRoute,
    forbiddenRoute,
    accountRoute,
    accountsRoute,
    accountDetailRoute,
    applicationsRoute,
    applicationDetailRoute,
    inviteTeacherRoute,
    feedbackDetailRoute,
    maintenanceDetailRoute,
    courseAdminRoute,
    materialDetailRoute,
    ...createAdminFeatureRoutes(pages),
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
