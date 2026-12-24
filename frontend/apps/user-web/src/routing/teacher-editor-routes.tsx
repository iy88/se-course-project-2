import { Link, useRouterState, Outlet, createRoute, useNavigate } from "@tanstack/react-router";
import { parseTeacherCoursePath } from "../identity";
import { requireEntry } from "./guards";
import { rootRoute, RouteFailure } from "./root-route";
import {
  CourseDraftEditor,
  isDraftTab,
  type DraftTab,
  EditorNavigation,
  type EditorLinkProps,
  SectionWorkspaceIndex,
  SectionWorkspaceLayout,
  SectionWorkspaceSection,
} from "@project2/course-editor";
import "@project2/course-editor/editor.css";
function draftTabSearch(search: Record<string, unknown>): { tab?: DraftTab } {
  return isDraftTab(search.tab) ? { tab: search.tab } : {};
}

function TeacherEditorLink({ route, ...props }: EditorLinkProps) {
  if (route.destination === "list") return <Link {...props} to="/teacher" />;
  const { courseId } = route;
  if (route.destination === "settings")
    return (
      <Link
        {...props}
        to="/teacher/courses/$courseId"
        params={{ courseId }}
        search={{ tab: route.tab }}
      />
    );
  return route.sectionId ? (
    <Link
      {...props}
      to="/teacher/courses/$courseId/sections/$sectionId"
      params={{ courseId, sectionId: route.sectionId }}
    />
  ) : (
    <Link {...props} to="/teacher/courses/$courseId/sections" params={{ courseId }} />
  );
}

function TeacherCourseRouteComponent() {
  const { courseId } = teacherCourseRoute.useParams();
  const search = teacherCourseRoute.useSearch();
  const navigate = useNavigate();
  return (
    <section className="page">
      <header className="page-head">
        <h1>教师工作区</h1>
        <p className="lead">维护课程设置、目录结构与审核发布。</p>
      </header>
      <EditorNavigation value={TeacherEditorLink}>
        <CourseDraftEditor
          courseId={courseId}
          tab={search.tab ?? "metadata"}
          onTabChange={(tab) =>
            void navigate({
              to: "/teacher/courses/$courseId",
              params: { courseId },
              search: { tab },
              replace: true,
            })
          }
          onBack={() => void navigate({ to: "/teacher" })}
        />
      </EditorNavigation>
    </section>
  );
}

export const teacherCourseRoute = createRoute({
  getParentRoute: () => rootRoute,
  path: "/teacher/courses/$courseId",
  validateSearch: draftTabSearch,
  beforeLoad: async ({ context, location }) => ({
    identity: await requireEntry(context.queryClient, location.pathname, location.pathname),
  }),
  component: TeacherCourseRouteComponent,
  errorComponent: ({ error }) => <RouteFailure error={error} />,
});

function TeacherSectionsLayoutRoute() {
  const { courseId } = teacherSectionsRoute.useParams();
  const location = useRouterState({
    select: (state) => parseTeacherCoursePath(state.location.pathname),
  });
  return (
    <EditorNavigation value={TeacherEditorLink}>
      <SectionWorkspaceLayout
        courseId={courseId}
        title="教师工作区"
        selectedSectionId={location?.kind === "section" ? location.sectionId : undefined}
      >
        <Outlet />
      </SectionWorkspaceLayout>
    </EditorNavigation>
  );
}

const teacherSectionsRoute = createRoute({
  getParentRoute: () => rootRoute,
  path: "/teacher/courses/$courseId/sections",
  beforeLoad: async ({ context, location }) => ({
    identity: await requireEntry(context.queryClient, location.pathname, location.pathname),
  }),
  component: TeacherSectionsLayoutRoute,
  errorComponent: ({ error }) => <RouteFailure error={error} />,
});

const teacherSectionsIndexRoute = createRoute({
  getParentRoute: () => teacherSectionsRoute,
  path: "/",
  component: SectionWorkspaceIndex,
});

function TeacherSectionRouteComponent() {
  const { sectionId } = teacherSectionRoute.useParams();
  return <SectionWorkspaceSection sectionId={sectionId} />;
}

const teacherSectionRoute = createRoute({
  getParentRoute: () => teacherSectionsRoute,
  path: "$sectionId",
  beforeLoad: async ({ context, location }) => ({
    identity: await requireEntry(context.queryClient, location.pathname, location.pathname),
  }),
  component: TeacherSectionRouteComponent,
  errorComponent: ({ error }) => <RouteFailure error={error} />,
});

export const teacherSectionsWithChildren = teacherSectionsRoute.addChildren([
  teacherSectionsIndexRoute,
  teacherSectionRoute,
]);
