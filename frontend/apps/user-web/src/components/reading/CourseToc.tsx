import { useLayoutEffect, useRef } from "react";
import type { CourseOutline } from "../../reading/api";
import { ReadingLink } from "./ReadingLink";

type ListProps = {
  courseId: string;
  outline: CourseOutline;
  currentSectionId?: string;
  resumeSectionId?: string;
  onNavigate?: () => void;
};

function numberedTitle(title: string, number: string) {
  const existing = title.match(/^(?:第\s*(\d+)\s*章|(\d+(?:\.\d+)*)(?=\s|[、：:.)）]|$))/u);
  return (existing?.[1] ?? existing?.[2]) === number ? title : `${number} ${title}`;
}

/** Chapter and section links shared by the sidebar column and the mobile drawer. */
export function CourseTocList({
  courseId,
  outline,
  currentSectionId,
  resumeSectionId,
  onNavigate,
}: ListProps) {
  const list = useRef<HTMLOListElement>(null);
  useLayoutEffect(() => {
    const panel = list.current?.closest<HTMLElement>(".reading-toc-sticky, dialog");
    const active = list.current?.querySelector<HTMLElement>(".is-current");
    if (!panel || !active) return;
    function reveal(panel: HTMLElement, active: HTMLElement) {
      const link = active.getBoundingClientRect();
      const viewport = panel.getBoundingClientRect();
      if (link.top < viewport.top || link.bottom > viewport.bottom)
        panel.scrollTop += link.top - viewport.top - panel.clientHeight / 2;
    }
    reveal(panel, active);
    if (panel instanceof HTMLDialogElement) {
      const observer = new MutationObserver(() => {
        if (panel.open) reveal(panel, active);
      });
      observer.observe(panel, { attributes: true, attributeFilter: ["open"] });
      return () => observer.disconnect();
    }
  }, [currentSectionId, resumeSectionId, outline]);
  return (
    <ol ref={list} className="reading-toc-chapters">
      {outline.chapters.map((chapter, chapterIndex) => (
        <li key={chapter.chapterId}>
          <p className="reading-toc-chapter">
            {numberedTitle(chapter.title, String(chapterIndex + 1))}
          </p>
          <ul>
            {chapter.sections.map((section, sectionIndex) => {
              const current = section.sectionId === currentSectionId;
              const resume = section.sectionId === resumeSectionId;
              return (
                <li key={section.sectionId}>
                  <ReadingLink
                    courseId={courseId}
                    sectionId={section.sectionId}
                    className={
                      current || resume ? "reading-toc-link is-current" : "reading-toc-link"
                    }
                    ariaCurrent={current ? "page" : resume ? "location" : undefined}
                    onNavigate={onNavigate}
                  >
                    {numberedTitle(section.title, `${chapterIndex + 1}.${sectionIndex + 1}`)}
                  </ReadingLink>
                </li>
              );
            })}
          </ul>
        </li>
      ))}
    </ol>
  );
}

type Props = {
  courseId: string;
  outline: CourseOutline;
  currentSectionId?: string;
  resumeSectionId?: string;
  courseName?: string;
};

/**
 * Chapter and section tree. It is a permanent left column on wide screens; narrow screens move the
 * same list into the header navigation drawer.
 */
export function CourseToc({
  courseId,
  outline,
  currentSectionId,
  resumeSectionId,
  courseName,
}: Props) {
  return (
    <nav className="reading-toc" aria-label="课程目录">
      <div className="reading-toc-sticky">
        {!currentSectionId ? (
          <h2 className="reading-toc-heading">课程目录</h2>
        ) : courseName ? (
          <p className="reading-toc-course">
            <ReadingLink courseId={courseId}>{courseName}</ReadingLink>
          </p>
        ) : null}
        <CourseTocList
          courseId={courseId}
          outline={outline}
          currentSectionId={currentSectionId}
          resumeSectionId={resumeSectionId}
        />
      </div>
    </nav>
  );
}

type ColumnProps = {
  courseId: string;
  outline: CourseOutline | undefined;
  currentSectionId?: string;
  resumeSectionId?: string;
  courseName?: string;
  loading: boolean;
  onRetry: () => void;
};

/** Left column with the outline, its loading state or its retry entry. */
export function TocColumn({
  courseId,
  outline,
  currentSectionId,
  resumeSectionId,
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
        resumeSectionId={resumeSectionId}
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
