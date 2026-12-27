import { NavigationIcon } from "@project2/ui/shell";
import { Link } from "@tanstack/react-router";
import { lazy, Suspense, useEffect, useState } from "react";
import { NetworkBoundary } from "../features/semantic/NetworkBoundary";
import { useCoursePosition } from "../hooks/use-recent-learning";
import { FeedbackForm } from "../components/reading/FeedbackForm";
import { CourseMaterials } from "../components/reading/CourseMaterials";
import { TocColumn } from "../components/reading/CourseToc";
import { ReadingFeedbackButton, ReadingHeader } from "../components/reading/ReadingHeader";
import { ReadingLink } from "../components/reading/ReadingLink";
import { CourseFavorite, PracticeLink } from "../features/practice/PracticeActions";
import { QaEntryLink } from "../features/qa/QaEntryLink";
import { VisitNotice } from "../components/reading/VisitNotice";
import { RetryPanel } from "../components/StatusPanel";
import { useCourseDetail, useCourseOutline } from "../hooks/use-course-reading";
import { useLearningVisit } from "../hooks/use-learning-visit";
import { readingErrorMessage } from "../messages";
import { isResourceId } from "../reading/api";

function CourseNetwork(props: { courseId: string; entrySectionId?: string }) {
  const [ChapterNetwork] = useState(() =>
    lazy(async () => ({
      default: (await import("../features/semantic/SemanticNetworkPage")).ChapterNetwork,
    })),
  );
  return (
    <Suspense
      fallback={
        <p className="muted" role="status">
          正在加载章节网络…
        </p>
      }
    >
      <ChapterNetwork {...props} />
    </Suspense>
  );
}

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
  const [materialsOpen, setMaterialsOpen] = useState(false);
  const [feedbackOpen, setFeedbackOpen] = useState(false);
  const contentId = outline.data?.contentId;
  const position = useCoursePosition(courseId, outline.data, visit.state);
  const { resume, entry } = position;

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
        lead={materialsOpen ? undefined : detail.data?.intro}
        actions={
          outline.data ? (
            <>
              <LearningEntry courseId={courseId} position={position} />
              {detail.data?.hasPractice && <PracticeLink courseId={courseId} />}
              <CourseFavorite courseId={courseId} />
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
        {detail.isError ? <p className="muted">课程简介和资料暂不可用。</p> : null}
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
          <CoursePanels
            courseId={courseId}
            contentId={contentId}
            hasChapters={Boolean(outline.data?.chapters.length)}
            entrySectionId={entry?.sectionId}
            materialsOpen={materialsOpen}
            setMaterialsOpen={setMaterialsOpen}
            detail={detail}
          />
        ) : null}
      </div>
    </div>
  );
}

function LearningEntry({
  courseId,
  position,
}: {
  courseId: string;
  position: ReturnType<typeof useCoursePosition>;
}) {
  if (position.pending)
    return (
      <span className="reading-entry-state" role="status">
        正在确认学习位置…
      </span>
    );
  if (position.failed)
    return (
      <span className="reading-entry-state" role="alert">
        学习位置暂不可用
        <button type="button" className="link-button" onClick={position.retry}>
          重试读取
        </button>
      </span>
    );
  if (!position.entry) return null;
  return (
    <ReadingLink courseId={courseId} sectionId={position.entry.sectionId} className="button">
      {position.resume ? "继续学习" : "开始学习"}
      <NavigationIcon name="forward" />
    </ReadingLink>
  );
}

function CoursePanels({
  courseId,
  contentId,
  hasChapters,
  entrySectionId,
  materialsOpen,
  setMaterialsOpen,
  detail,
}: {
  courseId: string;
  contentId: string;
  hasChapters: boolean;
  entrySectionId?: string;
  materialsOpen: boolean;
  setMaterialsOpen: (value: boolean) => void;
  detail: ReturnType<typeof useCourseDetail>;
}) {
  return (
    <>
      <div role="tablist" className="course-view-tabs" aria-label="课程视图">
        {(["课程主页", "课程资料"] as const).map((label, index) => {
          const active = materialsOpen === (index === 1);
          return (
            <button
              key={label}
              id={`course-tab-${index}`}
              type="button"
              role="tab"
              aria-selected={active}
              tabIndex={active ? 0 : -1}
              aria-controls={`course-panel-${index}`}
              onClick={() => setMaterialsOpen(index === 1)}
              onKeyDown={(event) => {
                if (!["ArrowLeft", "ArrowRight", "Home", "End"].includes(event.key)) return;
                event.preventDefault();
                const next = event.key === "Home" ? 0 : event.key === "End" ? 1 : 1 - index;
                setMaterialsOpen(next === 1);
                document.getElementById(`course-tab-${next}`)?.focus();
              }}
            >
              {label}
            </button>
          );
        })}
      </div>
      <div
        id="course-panel-0"
        role="tabpanel"
        aria-labelledby="course-tab-0"
        hidden={materialsOpen}
      >
        {!materialsOpen && hasChapters ? (
          <NetworkBoundary key={contentId} label="章节网络" className="reading-network-error">
            <CourseNetwork courseId={courseId} entrySectionId={entrySectionId} />
          </NetworkBoundary>
        ) : null}
      </div>
      <div
        id="course-panel-1"
        role="tabpanel"
        aria-labelledby="course-tab-1"
        hidden={!materialsOpen}
      >
        {detail.data?.contentId === contentId ? (
          <CourseMaterials key={contentId} first={detail.data} />
        ) : detail.isPending ? (
          <p role="status">正在读取资料…</p>
        ) : (
          <button type="button" className="link-button" onClick={() => void detail.refetch()}>
            重新加载课程资料
          </button>
        )}
      </div>
    </>
  );
}
