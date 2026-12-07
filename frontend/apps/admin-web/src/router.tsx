import { useQueryClient, type QueryClient } from "@tanstack/react-query";
import {
  createRootRouteWithContext,
  createRoute,
  createRouter,
  redirect,
  useRouter,
  type ErrorComponentProps,
} from "@tanstack/react-router";
import { AppShell } from "./AppShell";
import { IdentityFailure } from "./components/IdentityFailure";
import { LoadingScreen } from "./components/StatusPanel";
import { identityQuery, identityQueryKey, isAdministrator, type Identity } from "./identity";
import { AccountDetailPage } from "./pages/AccountDetailPage";
import { AccountsPage } from "./pages/AccountsPage";
import { ApplicationDetailPage } from "./pages/ApplicationDetailPage";
import { ApplicationsPage } from "./pages/ApplicationsPage";
import { ForbiddenPage } from "./pages/ForbiddenPage";
import { InviteTeacherPage } from "./pages/InviteTeacherPage";
import { SignInPage } from "./pages/SignInPage";
import { parseAccountSearch, parseApplicationSearch } from "./search";

type RouterContext = { queryClient: QueryClient };

/**
 * Waits for the identity check before a management route renders. An anonymous visitor is sent to
 * the sign-in page with the requested in-app target; a signed-in non-administrator is sent to the
 * refusal page, so no management view is ever rendered for that session.
 */
async function requireAdministrator(queryClient: QueryClient, pathname: string): Promise<Identity> {
  const identity = await queryClient.ensureQueryData(identityQuery);
  if (!identity) {
    throw redirect({ to: "/sign-in", search: { redirect: pathname } });
  }
  if (!isAdministrator(identity)) {
    throw redirect({ to: "/forbidden" });
  }
  return identity;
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
      throw redirect({ to: "/sign-in", search: {} });
    }
    if (!isAdministrator(identity)) {
      throw redirect({ to: "/forbidden" });
    }
    throw redirect({ to: "/accounts", search: { page: 1, size: 20, sort: "createdAt,desc" } });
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
  beforeLoad: async ({ context }) => {
    const identity = await context.queryClient.ensureQueryData(identityQuery);
    if (identity && isAdministrator(identity)) {
      throw redirect({ to: "/accounts", search: { page: 1, size: 20, sort: "createdAt,desc" } });
    }
  },
  component: SignInRoute,
  errorComponent: RouteFailure,
});

const forbiddenRoute = createRoute({
  getParentRoute: () => rootRoute,
  path: "/forbidden",
  component: ForbiddenPage,
});

function AccountsRoute() {
  return <AccountsPage search={accountsRoute.useSearch()} />;
}

const accountsRoute = createRoute({
  getParentRoute: () => rootRoute,
  path: "/accounts",
  validateSearch: parseAccountSearch,
  beforeLoad: async ({ context, location }) => {
    await requireAdministrator(context.queryClient, location.pathname);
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
    await requireAdministrator(context.queryClient, location.pathname);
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
    await requireAdministrator(context.queryClient, location.pathname);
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
    await requireAdministrator(context.queryClient, location.pathname);
  },
  component: ApplicationDetailRoute,
  errorComponent: RouteFailure,
});

const inviteTeacherRoute = createRoute({
  getParentRoute: () => rootRoute,
  path: "/invite-teacher",
  beforeLoad: async ({ context, location }) => {
    await requireAdministrator(context.queryClient, location.pathname);
  },
  component: InviteTeacherPage,
  errorComponent: RouteFailure,
});

export function createAppRouter(queryClient: QueryClient) {
  const routeTree = rootRoute.addChildren([
    indexRoute,
    signInRoute,
    forbiddenRoute,
    accountsRoute,
    accountDetailRoute,
    applicationsRoute,
    applicationDetailRoute,
    inviteTeacherRoute,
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
