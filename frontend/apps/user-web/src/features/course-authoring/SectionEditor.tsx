import { useEffect, useState } from "react";
import type { CourseDraftView } from "./api";
import { SectionBodyEditor } from "./SectionBodyEditor";

export function SectionEditor({
  courseId,
  draft,
  revision,
  onSaved,
  onRefresh,
}: {
  courseId: string;
  draft: CourseDraftView;
  revision: number;
  onSaved: (revision: number) => void;
  onRefresh: () => Promise<unknown>;
}) {
  const sections = draft.chapters.flatMap((chapter) =>
    chapter.sections.map((section) => ({
      sectionId: section.sectionId,
      title: section.title,
      chapterTitle: chapter.title,
    })),
  );
  const [selectedId, setSelectedId] = useState(() => sections[0]?.sectionId ?? "");

  useEffect(() => {
    if (!sections.some((section) => section.sectionId === selectedId)) {
      setSelectedId(sections[0]?.sectionId ?? "");
    }
  }, [sections, selectedId]);

  const selected = sections.find((section) => section.sectionId === selectedId);

  if (sections.length === 0) {
    return (
      <section className="panel">
        <h2>小节正文</h2>
        <p className="muted">请先在目录结构中添加小节，再编辑正文。</p>
      </section>
    );
  }

  return (
    <section className="panel" aria-labelledby="draft-section-heading">
      <h2 id="draft-section-heading">小节正文</h2>
      <div className="section-picker">
        <label className="field">
          <span>选择小节</span>
          <select value={selectedId} onChange={(event) => setSelectedId(event.target.value)}>
            {sections.map((section) => (
              <option key={section.sectionId} value={section.sectionId}>
                {section.chapterTitle} / {section.title}
              </option>
            ))}
          </select>
        </label>
      </div>
      {selected ? (
        <SectionBodyEditor
          key={selected.sectionId}
          courseId={courseId}
          sectionId={selected.sectionId}
          sectionTitle={selected.title}
          revision={revision}
          onSaved={onSaved}
          onRefresh={onRefresh}
        />
      ) : null}
    </section>
  );
}
