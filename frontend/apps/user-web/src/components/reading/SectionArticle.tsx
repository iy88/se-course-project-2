import { useState, type ReactNode } from "react";
import type { CourseSectionBody, SectionMaterialReference } from "../../reading/api";
import type { MarkdownRenderer } from "../../reading/types";
import { ReadingLink } from "./ReadingLink";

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
  return (
    <article className="reading-section" data-reading-state={mode}>
      <CourseCoverBanner key={courseId} courseId={courseId} />
      <header className="reading-section-head">
        {body.chapterTitle ? <p className="reading-section-chapter">{body.chapterTitle}</p> : null}
        <h1>{body.title}</h1>
        {onFeedbackSection || onFeedbackChapter ? (
          <div className="reading-section-actions">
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
          </div>
        ) : null}
      </header>
      {mode === "optimistic" ? (
        <p className="notice" role="status">
          正在校验内容版本，资料暂不可用。
        </p>
      ) : null}
      <MarkdownDisplay
        markdown={body.bodyMarkdown}
        references={body.references}
        renderReference={renderReference}
      />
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
