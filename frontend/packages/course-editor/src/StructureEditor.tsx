import { useEffect } from "react";
import type { CourseDraftView } from "./api";
import { ChapterEditor, StructureHeader } from "./StructureEditorParts";
import { useStructureEditing, useStructurePersistence } from "./structureEditorModel";

export function StructureEditor({
  courseId,
  draft,
  revision,
  onSaved,
  onRefresh,
  onDirtyChange,
}: {
  courseId: string;
  draft: CourseDraftView;
  revision: number;
  onSaved: (revision: number) => void;
  onRefresh: () => Promise<unknown>;
  onDirtyChange?: (dirty: boolean) => void;
}) {
  const editing = useStructureEditing(draft);
  const persistence = useStructurePersistence({
    courseId,
    revision,
    chapters: editing.chapters,
    markSaved: editing.markSaved,
    reloadFromDraft: editing.reloadFromDraft,
    onSaved,
    onRefresh,
  });
  const { chapters, handlers } = editing;

  useEffect(() => {
    onDirtyChange?.(editing.dirty);
  }, [editing.dirty, onDirtyChange]);

  useEffect(() => () => onDirtyChange?.(false), [onDirtyChange]);

  return (
    <section className="panel" aria-labelledby="draft-structure-heading">
      <StructureHeader busy={persistence.busy} onAddChapter={handlers.addChapter} />
      {chapters.length === 0 ? <p className="muted">还没有章节，请先添加章节。</p> : null}
      <div className="structure-list">
        {chapters.map((chapter, chapterIndex) => (
          <ChapterEditor
            key={chapter.key}
            courseId={courseId}
            chapter={chapter}
            chapterIndex={chapterIndex}
            chapterCount={chapters.length}
            busy={persistence.busy}
            previousChapterKey={chapters[chapterIndex - 1]?.key}
            nextChapterKey={chapters[chapterIndex + 1]?.key}
            handlers={handlers}
          />
        ))}
      </div>
      {persistence.error ? (
        <p className="notice notice-error" role="alert">
          {persistence.error}
        </p>
      ) : null}
      {persistence.conflict ? (
        <div className="notice notice-error" role="alert">
          <span>草稿已被其他编辑更新，你的未保存目录仍保留，请核对后再次保存。</span>
          <button type="button" className="link-button" onClick={persistence.reloadLatest}>
            加载最新内容
          </button>
        </div>
      ) : null}
      {persistence.status ? (
        <p className="notice" role="status">
          {persistence.status}
        </p>
      ) : null}
      <div className="actions">
        <button
          type="button"
          className="button"
          disabled={persistence.busy}
          onClick={() => void persistence.save()}
        >
          {persistence.busy ? "正在保存…" : "保存目录结构"}
        </button>
      </div>
    </section>
  );
}
