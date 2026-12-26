import { createRoute } from "@tanstack/react-router";
import { PracticePage } from "../features/practice/PracticePage";
import { practiceSearch } from "../features/practice/navigation";
import { LibraryPage } from "../features/library/Library";
import { rootRoute, RouteFailure } from "./root-route";
import { requireEntry } from "./guards";

const practiceRoute = createRoute({
  getParentRoute: () => rootRoute,
  path: "/practice/$courseId",
  validateSearch: practiceSearch,
  beforeLoad: ({ context, location }) =>
    requireEntry(context.queryClient, location.href, "/dashboard"),
  component: () => <PracticePage {...practiceRoute.useParams()} {...practiceRoute.useSearch()} />,
  errorComponent: ({ error }) => <RouteFailure error={error} />,
});
function personalRoute<T extends "/favorites" | "/practice-history" | "/mistakes">(path: T) {
  return createRoute({
    getParentRoute: () => rootRoute,
    path,
    beforeLoad: ({ context }) => requireEntry(context.queryClient, path, path),
    component: () => <LibraryPage path={path} />,
    errorComponent: ({ error }) => <RouteFailure error={error} />,
  });
}
export const libraryRoutes = [
  practiceRoute,
  personalRoute("/favorites"),
  personalRoute("/practice-history"),
  personalRoute("/mistakes"),
] as const;
