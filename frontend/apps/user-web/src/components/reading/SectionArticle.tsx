import type { ReactNode } from "react";
import type { CourseSectionBody, SectionMaterialReference } from "../../reading/api";
import type { MarkdownRenderer } from "../../reading/types";
import { NetworkLink } from "../../features/semantic/NetworkLink";
import { PracticeLink } from "../../features/practice/PracticeActions";
import { QaEntryLink } from "../../features/qa/QaEntryLink";
import { ReadingFeedbackButton, ReadingHeader } from "./ReadingHeader";
import { ReadingLink } from "./ReadingLink";

type Mode = "optimistic" | "direct" | "validated";

type Props = {
  courseId: string;
  body: CourseSectionBody;
  mode: Mode;
  MarkdownDisplay: MarkdownRenderer;
  renderReference: (reference: SectionMaterialReference) => ReactNode;
};

type HeadingProps = Pick<Props, "courseId" | "body" | "mode"> & {
  onFeedbackSection?: () => void;
  onFeedbackChapter?: () => void;
};

export function SectionHeading({
  courseId,
  body,
  mode,
  onFeedbackSection,
  onFeedbackChapter,
}: HeadingProps) {
  return (
    <ReadingHeader
      courseId={courseId}
      eyebrow={body.chapterTitle || undefined}
      title={body.title}
      onFeedbackChapter={onFeedbackChapter}
      actions={
        mode !== "optimistic" ? (
          <>
            {body.hasPractice && <PracticeLink courseId={courseId} sectionId={body.sectionId} />}
            <QaEntryLink courseId={courseId} sectionId={body.sectionId} />
            <NetworkLink courseId={courseId} sectionId={body.sectionId} />
            {onFeedbackSection ? (
              <ReadingFeedbackButton
                label="反馈本节内容"
                caption="纠错"
                onClick={onFeedbackSection}
              />
            ) : null}
          </>
        ) : undefined
      }
    />
  );
}

export function SectionArticle({ courseId, body, mode, MarkdownDisplay, renderReference }: Props) {
  return (
    <article className="reading-section" data-reading-state={mode}>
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
