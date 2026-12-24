import { lazy, Suspense } from "react";
import type { CourseAdminSearch } from "../search";
import { CourseReviewDetailPage } from "./CourseReviewDetailPage";
import { CourseReviewsPage } from "./CourseReviewsPage";
import { CourseTaxonomyPage } from "./CourseTaxonomyPage";
import { AllCourses } from "./AllCourses";

const AdminCourseEditor = lazy(() => import("./AdminCourseEditor"));
const tabs = [
  [undefined, "课程审核"],
  ["all", "全部课程"],
  ["taxonomy", "分类与标签"],
] as const;

export type CoursePageProps = {
  search: CourseAdminSearch;
  onChange: (next: CourseAdminSearch, replace?: boolean) => void;
};

export function CourseAdminPage({ search, onChange }: CoursePageProps) {
  const { reviewRequestId, view, courseId } = search;
  if (courseId)
    return (
      <Suspense fallback={<p role="status">正在加载课程编辑器…</p>}>
        <AdminCourseEditor key={courseId} search={search} courseId={courseId} onChange={onChange} />
      </Suspense>
    );
  return (
    <section className="page">
      <header className="page-head">
        <h1>课程管理</h1>
        <p className="lead">审核上线申请、编辑课程并维护分类与标签。</p>
      </header>
      {reviewRequestId ? (
        <CourseReviewDetailPage requestId={reviewRequestId} onBack={() => onChange({})} />
      ) : (
        <>
          <div className="tab-bar" role="tablist" aria-label="课程管理">
            {tabs.map(([key, label]) => (
              <button
                key={label}
                type="button"
                role="tab"
                aria-selected={view === key}
                className={view === key ? "tab-button is-active" : "tab-button"}
                onClick={() => {
                  if (view !== key) onChange({ view: key });
                }}
              >
                {label}
              </button>
            ))}
          </div>
          {view === "all" ? (
            <AllCourses search={search} onChange={onChange} />
          ) : view === "taxonomy" ? (
            <CourseTaxonomyPage />
          ) : (
            <CourseReviewsPage onOpenRequest={(id) => onChange({ reviewRequestId: id })} />
          )}
        </>
      )}
    </section>
  );
}
