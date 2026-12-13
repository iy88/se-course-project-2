import { useEffect, useState } from "react";
import type { VisitState } from "../../hooks/use-learning-visit";
import type { SectionReadingState } from "../../hooks/use-section-reading";
import { readingErrorMessage } from "../../messages";
import type { SectionMaterialReference } from "../../reading/api";
import { materialLabel } from "../../reading/labels";
import type { OutlineEntry } from "../../reading/prefetch-budget";
import type { FeedbackTarget, MarkdownRenderer } from "../../reading/types";
import { FeedbackForm } from "./FeedbackForm";
import { ReadingLink } from "./ReadingLink";
import { SectionArticle } from "./SectionArticle";
import { VisitNotice } from "./VisitNotice";
import { LoadingScreen, RetryPanel } from "../StatusPanel";

function renderReference(reference: SectionMaterialReference) {
  return <span className="reading-reference-label">{materialLabel(reference.displayMode)}</span>;
}

function RemovedSection({ courseId }: { courseId: string }) {
  return (
    <section className="status-card" role="alert">
      <h2>本节已下线</h2>
      <p>本节不再可读，已退回课程目录。</p>
      <ReadingLink courseId={courseId} className="button">
        返回课程目录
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

type Props = {
  courseId: string;
  sectionId: string;
  courseName: string | undefined;
  chapter: OutlineEntry | undefined;
  state: SectionReadingState;
  MarkdownDisplay: MarkdownRenderer;
  visitState: VisitState;
  onRefresh: () => void;
  onRetry: () => void;
  onRetryVisit: (contentId: string) => void;
};

/** Right column of the section route: body, neighbour entries, correction and visit notices. */
export function SectionReadingPane({
  courseId,
  sectionId,
  courseName,
  chapter,
  state,
  MarkdownDisplay,
  visitState,
  onRefresh,
  onRetry,
  onRetryVisit,
}: Props) {
  const [feedback, setFeedback] = useState<FeedbackMode | null>(null);
  useEffect(() => {
    setFeedback(null);
  }, [sectionId]);

  const readyBody = state.status === "ready" ? state.body : undefined;
  const target = feedbackTarget(feedback, readyBody, courseId, sectionId, chapter);

  return (
    <div className="reading-main">
      <p className="reading-breadcrumb">
        <ReadingLink courseId={courseId}>{courseName ?? "返回课程"}</ReadingLink>
      </p>
      <div className="reading-main-actions">
        <button type="button" className="button button-secondary button-sm" onClick={onRefresh}>
          刷新版本
        </button>
      </div>
      {state.status === "loading" ? <LoadingScreen label="正在加载本节…" /> : null}
      {state.status === "removed" ? <RemovedSection courseId={courseId} /> : null}
      {state.status === "failed" ? (
        <RetryPanel
          title="无法读取本节"
          message={readingErrorMessage(state.error)}
          onRetry={onRetry}
        />
      ) : null}
      {state.status === "optimistic" || state.status === "ready" ? (
        <SectionArticle
          courseId={courseId}
          body={state.body}
          mode={state.status === "optimistic" ? "optimistic" : state.source}
          MarkdownDisplay={MarkdownDisplay}
          renderReference={renderReference}
          onFeedbackSection={readyBody ? () => setFeedback("section") : undefined}
          onFeedbackChapter={readyBody && chapter ? () => setFeedback("chapter") : undefined}
        />
      ) : null}
      {target ? (
        <FeedbackForm
          target={target}
          title={feedback === "chapter" ? "反馈本章信息" : "反馈本节内容"}
          onDismiss={() => setFeedback(null)}
        />
      ) : null}
      <VisitNotice
        state={visitState}
        onRetry={() => {
          if (readyBody) onRetryVisit(readyBody.contentId);
        }}
      />
    </div>
  );
}
