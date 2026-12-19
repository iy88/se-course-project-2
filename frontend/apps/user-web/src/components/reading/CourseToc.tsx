import type { CourseOutline } from "../../reading/api";
import { ReadingLink } from "./ReadingLink";

type ListProps = {
  courseId: string;
  outline: CourseOutline;
  currentSectionId?: string;
  onNavigate?: () => void;
};

function numberedTitle(title: string, number: string) {
  const existing = title.match(/^(?:第\s*(\d+)\s*章|(\d+(?:\.\d+)*)(?=\s|[、：:.)）]|$))/u);
  return (existing?.[1] ?? existing?.[2]) === number ? title : `${number} ${title}`;
}

/** Chapter and section links shared by the sidebar column and the mobile drawer. */
export function CourseTocList({ courseId, outline, currentSectionId, onNavigate }: ListProps) {
  return (
    <ol className="reading-toc-chapters">
      {outline.chapters.map((chapter, chapterIndex) => (
        <li key={chapter.chapterId}>
          <p className="reading-toc-chapter">
            {numberedTitle(chapter.title, String(chapterIndex + 1))}
          </p>
          <ul>
            {chapter.sections.map((section, sectionIndex) => {
              const current = section.sectionId === currentSectionId;
              return (
                <li key={section.sectionId}>
                  <ReadingLink
                    courseId={courseId}
                    sectionId={section.sectionId}
                    className={current ? "reading-toc-link is-current" : "reading-toc-link"}
                    ariaCurrent={current ? "page" : undefined}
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
  courseName?: string;
};

/**
 * Chapter and section tree. It is a permanent left column on wide screens; narrow screens move the
 * same list into the header navigation drawer.
 */
export function CourseToc({ courseId, outline, currentSectionId, courseName }: Props) {
  return (
    <nav className="reading-toc" aria-label="课程目录">
      <div className="reading-toc-sticky">
        {courseName ? (
          <p className="reading-toc-course">
            <ReadingLink
              courseId={courseId}
              ariaCurrent={currentSectionId === undefined ? "page" : undefined}
            >
              {courseName}
            </ReadingLink>
          </p>
        ) : null}
        <CourseTocList courseId={courseId} outline={outline} currentSectionId={currentSectionId} />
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
