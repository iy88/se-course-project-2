import { EditorLink } from "./EditorLink";
import type { EditableChapter, EditableSection, StructureHandlers } from "./structureEditorModel";

export function StructureHeader({
  busy,
  onAddChapter,
}: {
  busy: boolean;
  onAddChapter: () => void;
}) {
  return (
    <div className="panel-heading">
      <h2 id="draft-structure-heading">目录结构</h2>
      <button
        type="button"
        className="button button-secondary button-sm"
        onClick={onAddChapter}
        disabled={busy}
      >
        添加章节
      </button>
    </div>
  );
}

function SectionRow({
  courseId,
  chapterKey,
  chapterIndex,
  section,
  sectionIndex,
  sectionCount,
  busy,
  previousChapterKey,
  nextChapterKey,
  handlers,
}: {
  courseId: string;
  chapterKey: string;
  chapterIndex: number;
  section: EditableSection;
  sectionIndex: number;
  sectionCount: number;
  busy: boolean;
  previousChapterKey: string | undefined;
  nextChapterKey: string | undefined;
  handlers: StructureHandlers;
}) {
  return (
    <li className="structure-row">
      <label className="field field-grow">
        <span>
          小节 {chapterIndex + 1}.{sectionIndex + 1}
        </span>
        <input
          value={section.title}
          onChange={(event) =>
            handlers.updateSection(chapterKey, section.key, { title: event.target.value })
          }
          disabled={busy}
        />
      </label>
      <div className="actions">
        {section.sectionId && !busy ? (
          <EditorLink
            route={{ destination: "sections", courseId, sectionId: section.sectionId }}
            className="button button-sm"
            title={`编辑「${section.title}」正文`}
          >
            小节正文
          </EditorLink>
        ) : (
          <span className="muted">{busy ? "保存中…" : "保存目录后可编辑正文"}</span>
        )}
        <button
          type="button"
          className="button button-secondary button-sm"
          disabled={busy || sectionIndex === 0}
          onClick={() => handlers.moveSection(chapterKey, section.key, -1)}
        >
          上移
        </button>
        <button
          type="button"
          className="button button-secondary button-sm"
          disabled={busy || sectionIndex === sectionCount - 1}
          onClick={() => handlers.moveSection(chapterKey, section.key, 1)}
        >
          下移
        </button>
        {previousChapterKey !== undefined ? (
          <button
            type="button"
            className="button button-secondary button-sm"
            disabled={busy}
            onClick={() =>
              handlers.moveSectionToChapter(chapterKey, section.key, previousChapterKey)
            }
          >
            移入上一章
          </button>
        ) : null}
        {nextChapterKey !== undefined ? (
          <button
            type="button"
            className="button button-secondary button-sm"
            disabled={busy}
            onClick={() => handlers.moveSectionToChapter(chapterKey, section.key, nextChapterKey)}
          >
            移入下一章
          </button>
        ) : null}
        <button
          type="button"
          className="button button-secondary button-sm"
          disabled={busy}
          onClick={() => handlers.removeSection(chapterKey, section.key)}
        >
          删除小节
        </button>
      </div>
    </li>
  );
}

export function ChapterEditor({
  courseId,
  chapter,
  chapterIndex,
  chapterCount,
  busy,
  previousChapterKey,
  nextChapterKey,
  handlers,
}: {
  courseId: string;
  chapter: EditableChapter;
  chapterIndex: number;
  chapterCount: number;
  busy: boolean;
  previousChapterKey: string | undefined;
  nextChapterKey: string | undefined;
  handlers: StructureHandlers;
}) {
  return (
    <article className="structure-chapter">
      <div className="structure-row">
        <label className="field field-grow">
          <span>章节 {chapterIndex + 1}</span>
          <input
            value={chapter.title}
            onChange={(event) => handlers.updateChapter(chapter.key, { title: event.target.value })}
            disabled={busy}
          />
        </label>
        <div className="actions">
          <button
            type="button"
            className="button button-secondary button-sm"
            disabled={busy || chapterIndex === 0}
            onClick={() => handlers.moveChapter(chapter.key, -1)}
          >
            上移
          </button>
          <button
            type="button"
            className="button button-secondary button-sm"
            disabled={busy || chapterIndex === chapterCount - 1}
            onClick={() => handlers.moveChapter(chapter.key, 1)}
          >
            下移
          </button>
          <button
            type="button"
            className="button button-secondary button-sm"
            disabled={busy}
            onClick={() => handlers.addSection(chapter.key)}
          >
            添加小节
          </button>
          <button
            type="button"
            className="button button-secondary button-sm"
            disabled={busy}
            onClick={() => handlers.removeChapter(chapter.key)}
          >
            删除章节
          </button>
        </div>
      </div>
      {chapter.sections.length === 0 ? (
        <p className="muted">本章节暂无小节。</p>
      ) : (
        <ul className="structure-sections">
          {chapter.sections.map((section, sectionIndex) => (
            <SectionRow
              key={section.key}
              courseId={courseId}
              chapterKey={chapter.key}
              chapterIndex={chapterIndex}
              section={section}
              sectionIndex={sectionIndex}
              sectionCount={chapter.sections.length}
              busy={busy}
              previousChapterKey={previousChapterKey}
              nextChapterKey={nextChapterKey}
              handlers={handlers}
            />
          ))}
        </ul>
      )}
    </article>
  );
}
