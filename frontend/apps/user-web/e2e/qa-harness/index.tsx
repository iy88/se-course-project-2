import { StrictMode } from "react";
import { QueryClient, QueryClientProvider } from "@tanstack/react-query";
import { createRoute, createRouter, RouterProvider } from "@tanstack/react-router";
import { createRoot } from "react-dom/client";
import { NotificationHost } from "@project2/ui/notifications";
import "@project2/account-ui/account-settings.css";
import "@project2/ui/shell.css";
import "@project2/ui/course-markdown.css";
import "../../src/styles.css";
import "../../src/site.css";
import { QaPage, type QaRouteSearch } from "../../src/features/qa/QaPage";
import { requireIdentity } from "../../src/routing/guards";
import { rootRoute, RouteFailure } from "../../src/routing/root-route";
import { qaComponents } from "./components";
import "./harness.css";

/** Test-only mount for the QA workspace until #119 registers the shared route/contracts. */

function readSearch(search: Record<string, unknown>): QaRouteSearch {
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
  validateSearch: readSearch,
  beforeLoad: async ({ context, location }) => {
    await requireIdentity(context.queryClient, location.pathname);
  },
  component: QaIndexRoute,
  errorComponent: ({ error }) => <RouteFailure error={error} />,
});

function QaIndexRoute() {
  const search = qaRoute.useSearch();
  return <QaPage sessionId={null} search={search} components={qaComponents} />;
}

const qaSessionRoute = createRoute({
  getParentRoute: () => rootRoute,
  path: "/qa/$sessionId",
  beforeLoad: async ({ context, location }) => {
    await requireIdentity(context.queryClient, location.pathname);
  },
  component: QaSessionRouteComponent,
  errorComponent: ({ error }) => <RouteFailure error={error} />,
});

function QaSessionRouteComponent() {
  const { sessionId } = qaSessionRoute.useParams();
  return <QaPage sessionId={sessionId} search={{}} components={qaComponents} />;
}

const fallbackRoute = createRoute({
  getParentRoute: () => rootRoute,
  path: "/$",
  component: () => <p>未找到页面</p>,
});

const queryClient = new QueryClient({
  defaultOptions: {
    queries: {
      retry: false,
      staleTime: 30_000,
      refetchOnWindowFocus: false,
      refetchOnReconnect: false,
    },
  },
});

const router = createRouter({
  routeTree: rootRoute.addChildren([qaRoute, qaSessionRoute, fallbackRoute]),
  context: { queryClient },
  defaultPreload: false,
});

const container = document.getElementById("root");
if (!container) {
  throw new Error("Missing QA harness root");
}

createRoot(container).render(
  <StrictMode>
    <QueryClientProvider client={queryClient}>
      <RouterProvider router={router} />
      <NotificationHost />
    </QueryClientProvider>
  </StrictMode>,
);
