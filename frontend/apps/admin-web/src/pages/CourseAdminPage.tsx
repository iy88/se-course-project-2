import { useState } from "react";
import { CourseReviewDetailPage } from "./CourseReviewDetailPage";
import { CourseReviewsPage } from "./CourseReviewsPage";
import { CourseTaxonomyPage } from "./CourseTaxonomyPage";

type CourseAdminPageProps = {
  reviewRequestId?: string;
  onOpenRequest: (requestId: string) => void;
  onBack: () => void;
};

export function CourseAdminPage({ reviewRequestId, onOpenRequest, onBack }: CourseAdminPageProps) {
  const [tab, setTab] = useState<"reviews" | "taxonomy">("reviews");

  if (reviewRequestId) {
    return (
      <section className="page">
        <header className="page-head">
          <h1>课程管理</h1>
          <p className="lead">审核课程上线申请并维护分类与标签目录。</p>
        </header>
        <CourseReviewDetailPage requestId={reviewRequestId} onBack={onBack} />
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
          aria-selected={tab === "reviews"}
          className={tab === "reviews" ? "tab-button is-active" : "tab-button"}
          onClick={() => setTab("reviews")}
        >
          课程审核
        </button>
        <button
          type="button"
          role="tab"
          aria-selected={tab === "taxonomy"}
          className={tab === "taxonomy" ? "tab-button is-active" : "tab-button"}
          onClick={() => setTab("taxonomy")}
        >
          分类与标签
        </button>
      </div>
      {tab === "reviews" ? (
        <CourseReviewsPage onOpenRequest={onOpenRequest} />
      ) : (
        <CourseTaxonomyPage />
      )}
    </section>
  );
}
