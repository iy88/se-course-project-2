import { useState } from "react";
import type { CourseOutline } from "../../reading/api";
import { ReadingLink } from "./ReadingLink";

type Props = {
  courseId: string;
  outline: CourseOutline;
  currentSectionId?: string;
  courseName?: string;
};

/**
 * Chapter and section tree. It is a permanent left column on wide screens; below 900px it becomes
 * an expandable panel whose links start collapsed.
 */
export function CourseToc({ courseId, outline, currentSectionId, courseName }: Props) {
  const [open, setOpen] = useState(false);

  return (
    <nav className="reading-toc" aria-label="课程目录" data-open={open}>
      <button
        type="button"
        className="reading-toc-toggle"
        aria-expanded={open}
        onClick={() => setOpen((current) => !current)}
      >
        {open ? "收起课程目录" : "展开课程目录"}
      </button>
      <div className="reading-toc-body">
        {courseName ? (
          <p className="reading-toc-course">
            <ReadingLink courseId={courseId}>{courseName}</ReadingLink>
          </p>
        ) : null}
        <ol className="reading-toc-chapters">
          {outline.chapters.map((chapter) => (
            <li key={chapter.chapterId}>
              <p className="reading-toc-chapter">{chapter.title}</p>
              <ul>
                {chapter.sections.map((section) => {
                  const current = section.sectionId === currentSectionId;
                  return (
                    <li key={section.sectionId}>
                      <ReadingLink
                        courseId={courseId}
                        sectionId={section.sectionId}
                        className={current ? "reading-toc-link is-current" : "reading-toc-link"}
                        ariaCurrent={current ? "page" : undefined}
                        onNavigate={() => setOpen(false)}
                      >
                        {section.title}
                      </ReadingLink>
                    </li>
                  );
                })}
              </ul>
            </li>
          ))}
        </ol>
      </div>
    </nav>
  );
}

type ColumnProps = {
  courseId: string;
  outline: CourseOutline | undefined;
  currentSectionId?: string;
  courseName?: string;
  loading: boolean;
  onRetry: () => void;
};

/** Left column with the outline, its loading state or its retry entry. */
export function TocColumn({
  courseId,
  outline,
  currentSectionId,
  courseName,
  loading,
  onRetry,
}: ColumnProps) {
  if (outline) {
    return (
      <CourseToc
        courseId={courseId}
        outline={outline}
        currentSectionId={currentSectionId}
        courseName={courseName}
      />
    );
  }
  return (
    <div className="reading-toc reading-toc-status">
      <p className="muted">{loading ? "正在加载课程目录…" : "课程目录加载失败。"}</p>
      {loading ? null : (
        <button type="button" className="link-button" onClick={onRetry}>
          重试
        </button>
      )}
    </div>
  );
}
