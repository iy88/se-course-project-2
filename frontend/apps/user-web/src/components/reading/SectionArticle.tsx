import type { ReactNode } from "react";
import type { CourseSectionBody, SectionMaterialReference } from "../../reading/api";
import type { MarkdownRenderer } from "../../reading/types";
import { ReadingHeader } from "./ReadingHeader";
import { ReadingLink } from "./ReadingLink";

type Mode = "optimistic" | "direct" | "validated";

type Props = {
  courseId: string;
  body: CourseSectionBody;
  mode: Mode;
  MarkdownDisplay: MarkdownRenderer;
  renderReference: (reference: SectionMaterialReference) => ReactNode;
  onFeedbackSection?: () => void;
  onFeedbackChapter?: () => void;
};

/** Current section body plus its neighbour entries and correction entries. */
export function SectionArticle({
  courseId,
  body,
  mode,
  MarkdownDisplay,
  renderReference,
  onFeedbackSection,
  onFeedbackChapter,
}: Props) {
  const actions =
    onFeedbackSection || onFeedbackChapter ? (
      <>
        {onFeedbackSection ? (
          <button type="button" className="link-button" onClick={onFeedbackSection}>
            反馈本节内容
          </button>
        ) : null}
        {onFeedbackChapter ? (
          <button type="button" className="link-button" onClick={onFeedbackChapter}>
            反馈本章信息
          </button>
        ) : null}
      </>
    ) : undefined;
  return (
    <article className="reading-section" data-reading-state={mode}>
      <ReadingHeader
        eyebrow={body.chapterTitle || undefined}
        title={body.title}
        actions={actions}
      />
      {mode === "optimistic" ? (
        <p className="notice" role="status">
          正在校验内容版本，资料暂不可用。
        </p>
      ) : null}
      <div className="reading-section-body">
        <MarkdownDisplay
          markdown={body.bodyMarkdown}
          references={body.references}
          renderReference={renderReference}
        />
      </div>
      <nav className="reading-section-nav" aria-label="相邻节">
        {body.prev ? (
          <ReadingLink
            courseId={courseId}
            sectionId={body.prev.sectionId}
            className="reading-section-link"
          >
            上一节：{body.prev.title}
          </ReadingLink>
        ) : (
          <span />
        )}
        {body.next ? (
          <ReadingLink
            courseId={courseId}
            sectionId={body.next.sectionId}
            className="reading-section-link reading-section-next"
          >
            下一节：{body.next.title}
          </ReadingLink>
        ) : (
          <span />
        )}
      </nav>
    </article>
  );
}
