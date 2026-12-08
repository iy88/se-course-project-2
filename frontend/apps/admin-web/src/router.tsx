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
import { AdminActivationPage } from "./pages/AdminActivationPage";
import { AccountDetailPage } from "./pages/AccountDetailPage";
import { AccountsPage } from "./pages/AccountsPage";
import { ApplicationDetailPage } from "./pages/ApplicationDetailPage";
import { ApplicationsPage } from "./pages/ApplicationsPage";
import { ForbiddenPage } from "./pages/ForbiddenPage";
import { InviteTeacherPage } from "./pages/InviteTeacherPage";
import { SignInPage } from "./pages/SignInPage";
import { parseAccountSearch, parseApplicationSearch, parseRestoreTarget, targetOf } from "./search";
import type { RestoreTarget } from "./search";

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

/** Sends the visitor back to the entry the address asked for, defaulting to the account list. */
function redirectFor(target: RestoreTarget) {
  switch (target.kind) {
    case "account-detail":
      return redirect({ to: "/accounts/$accountId", params: { accountId: target.accountId } });
    case "applications":
      return redirect({ to: "/teacher-applications", search: target.search });
    case "application-detail":
      return redirect({
        to: "/teacher-applications/$applicationId",
        params: { applicationId: target.applicationId },
      });
    case "invite-teacher":
      return redirect({ to: "/invite-teacher" });
    default:
      return redirect({ to: "/accounts", search: target.search });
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
  beforeLoad: async ({ context, search }) => {
    const identity = await context.queryClient.ensureQueryData(identityQuery);
    // An administrator who opens the sign-in entry still lands on the requested management target.
    if (identity && isAdministrator(identity)) {
      throw redirectFor(parseRestoreTarget(search.redirect));
    }
  },
  component: SignInRoute,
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

const inviteTeacherRoute = createRoute({
  getParentRoute: () => rootRoute,
  path: "/invite-teacher",
  beforeLoad: async ({ context, location }) => {
    await requireAdministrator(context.queryClient, targetOf(location.pathname, location.search));
  },
  component: InviteTeacherPage,
  errorComponent: RouteFailure,
});

export function createAppRouter(queryClient: QueryClient) {
  const routeTree = rootRoute.addChildren([
    indexRoute,
    signInRoute,
    activationRoute,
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
