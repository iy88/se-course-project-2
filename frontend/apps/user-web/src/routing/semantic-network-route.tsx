import { createRoute, lazyRouteComponent } from "@tanstack/react-router";
import { parseNetworkSearch } from "../features/semantic/route-search";
import { targetPath } from "../identity";
import { requireEntry } from "./guards";
import { rootRoute, RouteFailure } from "./root-route";

export const semanticNetworkRoute = createRoute({
  getParentRoute: () => rootRoute,
  path: "/semantic-network",
  validateSearch: parseNetworkSearch,
  beforeLoad: ({ context, location }) =>
    requireEntry(
      context.queryClient,
      targetPath(location.pathname, location.search),
      "/semantic-network",
    ),
  component: lazyRouteComponent(() => import("../features/semantic/SemanticNetworkPage")),
  errorComponent: ({ error }) => <RouteFailure error={error} />,
});
