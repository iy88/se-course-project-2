import { createRoute } from "@tanstack/react-router";
import { QaPage, type QaRouteSearch } from "../features/qa/QaPage";
import { targetPath } from "../identity";
import { requireEntry } from "./guards";
import { rootRoute, RouteFailure } from "./root-route";

function qaSearch(search: Record<string, unknown>): QaRouteSearch {
  return {
    courseId:
      typeof search.courseId === "string" && search.courseId !== "" ? search.courseId : undefined,
    sectionId:
      typeof search.sectionId === "string" && search.sectionId !== ""
        ? search.sectionId
        : undefined,
    materialVersionId:
      typeof search.materialVersionId === "string" && search.materialVersionId !== ""
        ? search.materialVersionId
        : undefined,
  };
}

const qaRoute = createRoute({
  getParentRoute: () => rootRoute,
  path: "/qa",
  validateSearch: qaSearch,
  beforeLoad: async ({ context, location }) => {
    await requireEntry(context.queryClient, targetPath(location.pathname, location.search), "/qa");
  },
  component: QaNewRouteComponent,
  errorComponent: ({ error }) => <RouteFailure error={error} />,
});

function QaNewRouteComponent() {
  const search = qaRoute.useSearch();
  return <QaPage sessionId={null} search={search} />;
}

const qaSessionRoute = createRoute({
  getParentRoute: () => rootRoute,
  path: "/qa/$sessionId",
  beforeLoad: async ({ context, location }) => {
    await requireEntry(context.queryClient, location.pathname, "/qa");
  },
  component: QaSessionRouteComponent,
  errorComponent: ({ error }) => <RouteFailure error={error} />,
});

function QaSessionRouteComponent() {
  const { sessionId } = qaSessionRoute.useParams();
  return <QaPage sessionId={sessionId} search={{}} />;
}

export function qaRoutes() {
  return [qaRoute, qaSessionRoute];
}
