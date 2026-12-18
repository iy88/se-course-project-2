import { NavigationIcon } from "@project2/ui/shell";
import { useEffect, useState, type ReactNode } from "react";
import type { VisitState } from "../../hooks/use-learning-visit";
import type { SectionReadingState } from "../../hooks/use-section-reading";
import { readingErrorMessage } from "../../messages";
import type { SectionMaterialReference } from "../../reading/api";
import type { OutlineEntry } from "../../reading/prefetch-budget";
import type { FeedbackTarget, MarkdownRenderer } from "../../reading/types";
import { FeedbackForm } from "./FeedbackForm";
import { MaterialReference } from "./MaterialReference";
import { ReadingLink } from "./ReadingLink";
import { SectionArticle } from "./SectionArticle";
import { VisitNotice } from "./VisitNotice";
import { LoadingScreen, RetryPanel } from "../StatusPanel";

function RemovedSection({ courseId }: { courseId: string }) {
  return (
    <section className="status-card" role="alert">
      <h2>本节已下线</h2>
      <p>本节不再可读，已退回课程目录。</p>
      <ReadingLink
        courseId={courseId}
        className="navigation-icon-link button"
        aria-label="返回课程目录"
        title="返回课程目录"
      >
        <NavigationIcon name="back" />
      </ReadingLink>
    </section>
  );
}

type FeedbackMode = "section" | "chapter";

function feedbackTarget(
  mode: FeedbackMode | null,
  readyBody: { contentId: string } | undefined,
  courseId: string,
  sectionId: string,
  chapter: OutlineEntry | undefined,
): FeedbackTarget | undefined {
  if (!mode || !readyBody) return undefined;
  if (mode === "section") {
    return {
      targetType: "section",
      type: "section_content",
      targetId: sectionId,
      contentId: readyBody.contentId,
      courseId,
    };
  }
  if (!chapter) return undefined;
  return {
    targetType: "chapter",
    type: "chapter_metadata",
    targetId: chapter.chapterId,
    contentId: readyBody.contentId,
    courseId,
  };
}

function readyBodyOf(state: SectionReadingState) {
  return state.status === "ready" ? state.body : undefined;
}

function displayedBodyOf(state: SectionReadingState) {
  return state.status === "optimistic" || state.status === "ready" ? state.body : undefined;
}

type Props = {
  courseId: string;
  sectionId: string;
  chapter: OutlineEntry | undefined;
  state: SectionReadingState;
  MarkdownDisplay: MarkdownRenderer;
  visitState: VisitState;
  onRetry: () => void;
  onRetryVisit: (contentId: string) => void;
};

function SectionStatusView({
  courseId,
  state,
  onRetry,
}: {
  courseId: string;
  state: SectionReadingState;
  onRetry: () => void;
}) {
  if (state.status === "loading") return <LoadingScreen label="正在加载本节…" />;
  if (state.status === "removed") return <RemovedSection courseId={courseId} />;
  if (state.status === "failed") {
    return (
      <RetryPanel
        title="无法读取本节"
        message={readingErrorMessage(state.error)}
        onRetry={onRetry}
      />
    );
  }
  return null;
}

function ActiveSectionArticle({
  courseId,
  chapter,
  state,
  MarkdownDisplay,
  renderReference,
  onFeedback,
}: {
  courseId: string;
  chapter: OutlineEntry | undefined;
  state: SectionReadingState;
  MarkdownDisplay: MarkdownRenderer;
  renderReference: (reference: SectionMaterialReference) => ReactNode;
  onFeedback: (mode: FeedbackMode) => void;
}) {
  if (state.status !== "optimistic" && state.status !== "ready") return null;
  const readyBody = state.status === "ready" ? state.body : undefined;
  return (
    <SectionArticle
      courseId={courseId}
      body={state.body}
      mode={state.status === "optimistic" ? "optimistic" : state.source}
      MarkdownDisplay={MarkdownDisplay}
      renderReference={renderReference}
      onFeedbackSection={readyBody ? () => onFeedback("section") : undefined}
      onFeedbackChapter={readyBody && chapter ? () => onFeedback("chapter") : undefined}
    />
  );
}

function FeedbackPanel({
  feedback,
  target,
  onDismiss,
}: {
  feedback: FeedbackMode | null;
  target: FeedbackTarget | undefined;
  onDismiss: () => void;
}) {
  if (target === undefined) return null;
  return (
    <FeedbackForm
      target={target}
      title={feedback === "chapter" ? "反馈本章信息" : "反馈本节内容"}
      onDismiss={onDismiss}
    />
  );
}

function CourseCoverBanner({ courseId }: { courseId: string }) {
  const [failed, setFailed] = useState(false);
  if (failed) return null;
  return (
    <div className="reading-hero">
      <img
        className="reading-hero-image"
        src={`/api/v1/public/course-covers/${encodeURIComponent(courseId)}`}
        alt=""
        onError={() => setFailed(true)}
      />
    </div>
  );
}

/** Right column of the section route: cover banner, body, neighbour entries and notices. */
export function SectionReadingPane({
  courseId,
  sectionId,
  chapter,
  state,
  MarkdownDisplay,
  visitState,
  onRetry,
  onRetryVisit,
}: Props) {
  const [feedback, setFeedback] = useState<FeedbackMode | null>(null);
  useEffect(() => {
    setFeedback(null);
  }, [sectionId]);

  const readyBody = readyBodyOf(state);
  const displayedBody = displayedBodyOf(state);
  const target = feedbackTarget(feedback, readyBody, courseId, sectionId, chapter);
  const renderReference = (reference: SectionMaterialReference) => (
    <MaterialReference
      courseId={courseId}
      sectionId={sectionId}
      contentId={displayedBody?.contentId ?? ""}
      reference={reference}
      ready={state.status === "ready"}
    />
  );

  return (
    <>
      <CourseCoverBanner key={courseId} courseId={courseId} />
      <div className="reading-main">
        <SectionStatusView courseId={courseId} state={state} onRetry={onRetry} />
        <ActiveSectionArticle
          courseId={courseId}
          chapter={chapter}
          state={state}
          MarkdownDisplay={MarkdownDisplay}
          renderReference={renderReference}
          onFeedback={setFeedback}
        />
        <FeedbackPanel feedback={feedback} target={target} onDismiss={() => setFeedback(null)} />
        <VisitNotice
          state={visitState}
          onRetry={() => {
            if (readyBody) onRetryVisit(readyBody.contentId);
          }}
        />
      </div>
    </>
  );
}
