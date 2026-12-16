import { useQueryClient, type QueryClient } from "@tanstack/react-query";
import { createRootRouteWithContext, useRouter } from "@tanstack/react-router";
import { AppShell } from "../AppShell";
import { IdentityFailure } from "../components/IdentityFailure";
import { identityQuery } from "../identity";

export type RouterContext = { queryClient: QueryClient };

/** Route-level fallback for a failed guard; the shell owns the identity check itself. */
export function RouteFailure({ error }: { error: unknown }) {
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

export const rootRoute = createRootRouteWithContext<RouterContext>()({
  component: AppShell,
  errorComponent: ({ error }) => <RouteFailure error={error} />,
});
