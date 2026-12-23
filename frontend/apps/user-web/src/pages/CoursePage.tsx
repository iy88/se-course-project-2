import { NavigationIcon } from "@project2/ui/shell";
import { Link } from "@tanstack/react-router";
import { lazy, Suspense, useEffect, useState } from "react";
import { useCoursePosition } from "../hooks/use-recent-learning";
import { FeedbackForm } from "../components/reading/FeedbackForm";
import { TocColumn } from "../components/reading/CourseToc";
import { ReadingFeedbackButton, ReadingHeader } from "../components/reading/ReadingHeader";
import { ReadingLink } from "../components/reading/ReadingLink";
import { QaEntryLink } from "../features/qa/QaEntryLink";
import { VisitNotice } from "../components/reading/VisitNotice";
import { RetryPanel } from "../components/StatusPanel";
import { useCourseDetail, useCourseOutline } from "../hooks/use-course-reading";
import { useLearningVisit } from "../hooks/use-learning-visit";
import { readingErrorMessage } from "../messages";
import { isResourceId } from "../reading/api";
import { firstSectionOf } from "../reading/prefetch-budget";

const ChapterNetwork = lazy(async () => ({
  default: (await import("../features/semantic/SemanticNetworkPage")).ChapterNetwork,
}));

function InvalidCourse() {
  return (
    <section className="status-card" role="alert">
      <div className="back-heading">
        <Link
          to="/courses"
          search={{}}
          className="back-link"
          aria-label="返回课程目录"
          title="返回课程目录"
        >
          <NavigationIcon name="back" />
        </Link>
        <h2>无法打开该课程</h2>
      </div>
      <p>课程地址无效，请从课程目录重新进入。</p>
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
  const resume = useCoursePosition(courseId, outline.data);
  const entry = resume ?? (outline.data ? firstSectionOf(outline.data) : undefined);

  useEffect(() => {
    if (contentId) void visit.report({ courseId, contentId });
  }, [courseId, contentId, visit.report]);

  if (!valid) return <InvalidCourse />;

  return (
    <div className="reading-page">
      <ReadingHeader
        courseId={courseId}
        position={resume?.title}
        title={detail.data?.name ?? "课程学习"}
        lead={detail.data?.intro}
        actions={
          outline.data ? (
            <>
              {entry && (
                <ReadingLink courseId={courseId} sectionId={entry.sectionId} className="button">
                  {resume ? "继续学习" : "开始学习"}
                  <NavigationIcon name="forward" />
                </ReadingLink>
              )}
              <QaEntryLink courseId={courseId} />
              {contentId ? (
                <ReadingFeedbackButton
                  label="反馈课程信息"
                  caption="纠错"
                  onClick={() => setFeedbackOpen(true)}
                />
              ) : null}
            </>
          ) : undefined
        }
      />
      <TocColumn
        courseId={courseId}
        outline={outline.data}
        resumeSectionId={resume?.sectionId}
        courseName={detail.data?.name}
        loading={outline.isPending}
        onRetry={() => void outline.refetch()}
      />
      <div className="reading-main">
        {detail.isError ? <p className="muted">课程简介暂不可用。</p> : null}
        {outline.isError ? (
          <RetryPanel
            title="无法加载课程目录"
            message={readingErrorMessage(outline.error)}
            onRetry={() => void outline.refetch()}
            busy={outline.isFetching}
          />
        ) : null}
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
        {contentId ? (
          <Suspense fallback={null}>
            <ChapterNetwork key={contentId} courseId={courseId} entrySectionId={entry?.sectionId} />
          </Suspense>
        ) : null}
      </div>
    </div>
  );
}
