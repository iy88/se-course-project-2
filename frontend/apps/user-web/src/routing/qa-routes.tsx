import { createRoute } from "@tanstack/react-router";
import {
  parseQaRouteSearch,
  qaRoute as qaPath,
  qaSessionRoute as qaSessionPath,
} from "@project2/api-client";
import { QaPage } from "../features/qa/QaPage";
import { productionQaComponents } from "../features/qa/production-components";
import { targetPath } from "../identity";
import { requireEntry } from "./guards";
import { rootRoute, RouteFailure } from "./root-route";

const qaWorkspaceRoute = createRoute({
  getParentRoute: () => rootRoute,
  path: qaPath,
  validateSearch: parseQaRouteSearch,
  beforeLoad: async ({ context, location }) => {
    await requireEntry(
      context.queryClient,
      targetPath(location.pathname, location.search),
      location.pathname,
    );
  },
  component: QaIndexRouteComponent,
  errorComponent: ({ error }) => <RouteFailure error={error} />,
});

function QaIndexRouteComponent() {
  const search = qaWorkspaceRoute.useSearch();
  return <QaPage sessionId={null} search={search} components={productionQaComponents} />;
}

const qaSessionWorkspaceRoute = createRoute({
  getParentRoute: () => rootRoute,
  path: qaSessionPath,
  beforeLoad: async ({ context, location }) => {
    await requireEntry(
      context.queryClient,
      targetPath(location.pathname, location.search),
      location.pathname,
    );
  },
  component: QaSessionWorkspaceRouteComponent,
  errorComponent: ({ error }) => <RouteFailure error={error} />,
});

function QaSessionWorkspaceRouteComponent() {
  const { sessionId } = qaSessionWorkspaceRoute.useParams();
  return <QaPage sessionId={sessionId} search={{}} components={productionQaComponents} />;
}

export function qaWorkspaceRoutes() {
  return [qaWorkspaceRoute, qaSessionWorkspaceRoute] as const;
}
