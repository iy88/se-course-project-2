import { NavigationIcon } from "@project2/ui/shell";
import { Link } from "@tanstack/react-router";
import type { CourseDraftView } from "./api";

export function SectionTree({
  courseId,
  chapters,
  selectedSectionId,
  onSelectSection,
}: {
  courseId: string;
  chapters: CourseDraftView["chapters"];
  selectedSectionId?: string;
  onSelectSection?: () => void;
}) {
  if (chapters.length === 0) {
    return (
      <div className="section-tree-empty">
        <p className="muted">还没有章节，请先维护目录结构。</p>
        <Link
          className="navigation-icon-link button button-secondary button-sm"
          to="/teacher/courses/$courseId"
          params={{ courseId }}
          search={{ tab: "structure" }}
          aria-label="前往目录结构"
          title="前往目录结构"
        >
          <NavigationIcon name="forward" />
        </Link>
      </div>
    );
  }

  return (
    <nav className="section-tree-nav" aria-label="章节目录">
      {chapters.map((chapter) => (
        <section key={chapter.chapterId} className="section-tree-chapter">
          <h3 className="section-tree-chapter-title">{chapter.title}</h3>
          {chapter.sections.length === 0 ? (
            <p className="muted">本章暂无小节。</p>
          ) : (
            <ul className="section-tree-list">
              {chapter.sections.map((section) => {
                const selected = section.sectionId === selectedSectionId;
                return (
                  <li key={section.sectionId}>
                    <Link
                      to="/teacher/courses/$courseId/sections/$sectionId"
                      params={{ courseId, sectionId: section.sectionId }}
                      className={selected ? "section-tree-link is-active" : "section-tree-link"}
                      aria-current={selected ? "page" : undefined}
                      onClick={onSelectSection}
                    >
                      {section.title}
                    </Link>
                  </li>
                );
              })}
            </ul>
          )}
        </section>
      ))}
    </nav>
  );
}
