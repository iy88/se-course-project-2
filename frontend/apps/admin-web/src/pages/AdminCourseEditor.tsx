import { Link, useSearch } from "@tanstack/react-router";
import {
  CourseDraftEditor,
  EditorNavigation,
  SectionWorkspaceIndex,
  SectionWorkspaceSection,
  SectionWorkspaceLayout,
  type EditorLinkProps,
} from "@project2/course-editor";
import "@project2/course-editor/editor.css";
import type { CoursePageProps } from "./CourseAdminPage";
import type { CourseAdminSearch } from "../search";

function listSearch({ keyword, page, size }: CourseAdminSearch): CourseAdminSearch {
  return { view: "all", keyword, page, size };
}
function AdminEditorLink({ route, ...props }: EditorLinkProps) {
  const search = listSearch(useSearch({ from: "/courses" }));
  if (route.destination === "settings")
    return (
      <Link
        {...props}
        to="/courses"
        search={{ ...search, courseId: route.courseId, draftTab: route.tab }}
      />
    );
  if (route.destination === "sections")
    return (
      <Link
        {...props}
        to="/courses"
        search={{ ...search, courseId: route.courseId, sectionId: route.sectionId ?? "index" }}
      />
    );
  return <Link {...props} to="/courses" search={search} />;
}

export default function AdminCourseEditor({
  courseId,
  search,
  onChange,
}: CoursePageProps & { courseId: string }) {
  const { sectionId } = search;
  return (
    <div className="admin-course-editor">
      <EditorNavigation value={AdminEditorLink}>
        {sectionId ? (
          <SectionWorkspaceLayout
            courseId={courseId}
            selectedSectionId={sectionId === "index" ? undefined : sectionId}
            title="课程管理"
          >
            {sectionId === "index" ? (
              <SectionWorkspaceIndex />
            ) : (
              <SectionWorkspaceSection sectionId={sectionId} />
            )}
          </SectionWorkspaceLayout>
        ) : (
          <section className="page">
            <header className="page-head">
              <h1>编辑课程</h1>
              <p className="lead">保存后仅更新草稿，提交审核并发布后才会更新上线内容。</p>
            </header>
            <CourseDraftEditor
              courseId={courseId}
              tab={search.draftTab ?? "metadata"}
              onTabChange={(draftTab) => onChange({ ...search, draftTab }, true)}
              onBack={() => onChange(listSearch(search))}
            />
          </section>
        )}
      </EditorNavigation>
    </div>
  );
}
