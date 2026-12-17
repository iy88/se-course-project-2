import { NavigationIcon } from "@project2/ui/shell";
import { Link } from "@tanstack/react-router";
import { useEffect, useState } from "react";
import { FeedbackForm } from "../components/reading/FeedbackForm";
import { TocColumn } from "../components/reading/CourseToc";
import { ReadingLink } from "../components/reading/ReadingLink";
import { VisitNotice } from "../components/reading/VisitNotice";
import { RetryPanel } from "../components/StatusPanel";
import { useCourseDetail, useCourseOutline } from "../hooks/use-course-reading";
import { useLearningVisit } from "../hooks/use-learning-visit";
import { readingErrorMessage } from "../messages";
import { isResourceId } from "../reading/api";
import { firstSectionOf } from "../reading/prefetch-budget";

function InvalidCourse() {
  return (
    <section className="status-card" role="alert">
      <h2>无法打开该课程</h2>
      <p>课程地址无效，请从课程目录重新进入。</p>
      <Link
        to="/courses"
        search={{}}
        className="navigation-icon-link button"
        aria-label="返回课程目录"
        title="返回课程目录"
      >
        <NavigationIcon name="back" />
      </Link>
    </section>
  );
}

/**
 * Course home. It owns the outline, the intro and the course-level access confirmation; opening a
 * section is a separate route with its own confirmation.
 */
export function CoursePage({ courseId }: { courseId: string }) {
  const valid = isResourceId(courseId);
  const outline = useCourseOutline(courseId, valid);
  const detail = useCourseDetail(courseId, valid);
  const visit = useLearningVisit();
  const [feedbackOpen, setFeedbackOpen] = useState(false);
  const contentId = outline.data?.contentId;
  const first = outline.data ? firstSectionOf(outline.data) : undefined;

  useEffect(() => {
    if (contentId) void visit.report({ courseId, contentId });
  }, [courseId, contentId, visit.report]);

  if (!valid) return <InvalidCourse />;

  return (
    <div className="reading-page">
      <TocColumn
        courseId={courseId}
        outline={outline.data}
        loading={outline.isPending}
        onRetry={() => void outline.refetch()}
      />
      <div className="reading-main">
        <p className="reading-breadcrumb">
          <Link
            to="/courses"
            search={{}}
            aria-label="返回课程目录"
            title="返回课程目录"
            className="navigation-icon-link"
          >
            <NavigationIcon name="back" />
          </Link>
        </p>
        <header className="reading-course-head">
          <h1>{detail.data?.name ?? "课程学习"}</h1>
          {detail.data ? <p className="lead">{detail.data.intro}</p> : null}
          {detail.isError ? <p className="muted">课程简介暂不可用。</p> : null}
        </header>
        {outline.isError ? (
          <RetryPanel
            title="无法加载课程目录"
            message={readingErrorMessage(outline.error)}
            onRetry={() => void outline.refetch()}
            busy={outline.isFetching}
          />
        ) : null}
        <div className="reading-course-actions">
          {first ? (
            <ReadingLink courseId={courseId} sectionId={first.sectionId} className="button">
              开始学习
            </ReadingLink>
          ) : null}
          {contentId ? (
            <button
              type="button"
              className="button button-secondary"
              onClick={() => setFeedbackOpen(true)}
            >
              反馈课程信息
            </button>
          ) : null}
        </div>
        {first ? <p className="muted">从「{first.title}」开始。</p> : null}
        {contentId && feedbackOpen ? (
          <FeedbackForm
            target={{
              targetType: "course",
              type: "course_metadata",
              targetId: courseId,
              contentId,
            }}
            title="反馈课程信息"
            onDismiss={() => setFeedbackOpen(false)}
          />
        ) : null}
        <VisitNotice
          state={visit.state}
          onRetry={() => {
            if (contentId) void visit.retry({ courseId, contentId });
          }}
        />
      </div>
    </div>
  );
}
