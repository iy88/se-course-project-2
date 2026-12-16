import { useState } from "react";
import { CourseReviewDetailPage } from "./CourseReviewDetailPage";
import { CourseReviewsPage } from "./CourseReviewsPage";
import { CourseTaxonomyPage } from "./CourseTaxonomyPage";

type CourseAdminView =
  | { kind: "reviews" }
  | { kind: "detail"; requestId: string }
  | { kind: "taxonomy" };

export function CourseAdminPage() {
  const [view, setView] = useState<CourseAdminView>({ kind: "reviews" });

  if (view.kind === "detail") {
    return (
      <section className="page">
        <header className="page-head">
          <h1>课程管理</h1>
          <p className="lead">审核课程上线申请并维护分类与标签目录。</p>
        </header>
        <CourseReviewDetailPage
          requestId={view.requestId}
          onBack={() => setView({ kind: "reviews" })}
        />
      </section>
    );
  }

  return (
    <section className="page">
      <header className="page-head">
        <h1>课程管理</h1>
        <p className="lead">审核课程上线申请并维护分类与标签目录。</p>
      </header>
      <div className="tab-bar" role="tablist" aria-label="课程管理">
        <button
          type="button"
          role="tab"
          aria-selected={view.kind === "reviews"}
          className={view.kind === "reviews" ? "tab-button is-active" : "tab-button"}
          onClick={() => setView({ kind: "reviews" })}
        >
          课程审核
        </button>
        <button
          type="button"
          role="tab"
          aria-selected={view.kind === "taxonomy"}
          className={view.kind === "taxonomy" ? "tab-button is-active" : "tab-button"}
          onClick={() => setView({ kind: "taxonomy" })}
        >
          分类与标签
        </button>
      </div>
      {view.kind === "reviews" ? (
        <CourseReviewsPage onOpenRequest={(requestId) => setView({ kind: "detail", requestId })} />
      ) : (
        <CourseTaxonomyPage />
      )}
    </section>
  );
}
