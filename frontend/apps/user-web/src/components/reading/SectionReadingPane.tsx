import { NavigationIcon } from "@project2/ui/shell";
import { useEffect, useState, type ReactNode } from "react";
import type { VisitState } from "../../hooks/use-learning-visit";
import type { SectionReadingState } from "../../hooks/use-section-reading";
import { readingErrorMessage } from "../../messages";
import type { SectionMaterialReference } from "../../reading/api";
import type { OutlineEntry } from "../../reading/prefetch-budget";
import type { FeedbackTarget, MarkdownRenderer } from "../../reading/types";
import { CourseCoverBanner } from "./CourseCoverBanner";
import { FeedbackForm } from "./FeedbackForm";
import { MaterialReference } from "./MaterialReference";
import { ReadingLink } from "./ReadingLink";
import { QaEntryLink } from "../../features/qa/QaEntryLink";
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

type FeedbackSelection =
  | { kind: "section" }
  | { kind: "chapter" }
  | { kind: "material"; target: FeedbackTarget };

function feedbackTarget(
  selection: FeedbackSelection | null,
  readyBody: { contentId: string; references: SectionMaterialReference[] } | undefined,
  courseId: string,
  sectionId: string,
  chapter: OutlineEntry | undefined,
): FeedbackTarget | undefined {
  if (selection?.kind === "material") return selection.target;
  if (!selection || !readyBody) return undefined;
  if (selection.kind === "section") {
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
  onFeedback: (selection: FeedbackSelection) => void;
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
      onFeedbackSection={readyBody ? () => onFeedback({ kind: "section" }) : undefined}
      onFeedbackChapter={readyBody && chapter ? () => onFeedback({ kind: "chapter" }) : undefined}
    />
  );
}

function FeedbackPanel({
  feedback,
  target,
  onDismiss,
}: {
  feedback: FeedbackSelection | null;
  target: FeedbackTarget | undefined;
  onDismiss: () => void;
}) {
  if (target === undefined) return null;
  return (
    <FeedbackForm
      target={target}
      title={
        feedback?.kind === "chapter"
          ? "反馈本章信息"
          : feedback?.kind === "material"
            ? "反馈资料内容"
            : "反馈本节内容"
      }
      onDismiss={onDismiss}
    />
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
  const [feedback, setFeedback] = useState<FeedbackSelection | null>(null);
  useEffect(() => {
    setFeedback(null);
  }, [courseId, sectionId]);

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
      onFeedback={
        state.status === "ready" && reference.materialVersionId
          ? (targetId, materialOpenVisitId) =>
              setFeedback({
                kind: "material",
                target: {
                  targetType: "material",
                  type: "material_content",
                  targetId,
                  materialOpenVisitId,
                },
              })
          : undefined
      }
    />
  );

  return (
    <div className="reading-main">
      <CourseCoverBanner key={courseId} courseId={courseId} />
      {state.status === "ready" ? (
        <div className="qa-entry-row">
          <QaEntryLink courseId={courseId} sectionId={sectionId} />
        </div>
      ) : null}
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
  );
}
