import { useState } from "react";
import {
  courseAuthoringApi,
  type CourseDraftChapterInput,
  type CourseDraftStructureView,
  type CourseDraftView,
} from "./api";
import { courseErrorMessage, isDraftConflict } from "./messages";

export type EditableSection = {
  key: string;
  sectionId?: string;
  title: string;
};

export type EditableChapter = {
  key: string;
  chapterId?: string;
  title: string;
  sections: EditableSection[];
};

type StructureInput = CourseDraftChapterInput;
type StructureView = CourseDraftStructureView;

export type StructureHandlers = {
  updateChapter: (chapterKey: string, patch: Partial<EditableChapter>) => void;
  updateSection: (chapterKey: string, sectionKey: string, patch: Partial<EditableSection>) => void;
  addChapter: () => void;
  addSection: (chapterKey: string) => void;
  removeChapter: (chapterKey: string) => void;
  removeSection: (chapterKey: string, sectionKey: string) => void;
  moveChapter: (chapterKey: string, delta: number) => void;
  moveSection: (chapterKey: string, sectionKey: string, delta: number) => void;
  moveSectionToChapter: (chapterKey: string, sectionKey: string, targetChapterKey: string) => void;
};

function newKey(): string {
  return crypto.randomUUID();
}

function fromDraft(draft: CourseDraftView): EditableChapter[] {
  return draft.chapters.map((chapter) => ({
    key: newKey(),
    chapterId: chapter.chapterId,
    title: chapter.title,
    sections: chapter.sections.map((section) => ({
      key: newKey(),
      sectionId: section.sectionId,
      title: section.title,
    })),
  }));
}

function fromView(view: StructureView): EditableChapter[] {
  return view.chapters.map((chapter) => ({
    key: newKey(),
    chapterId: chapter.chapterId,
    title: chapter.title,
    sections: chapter.sections.map((section) => ({
      key: newKey(),
      sectionId: section.sectionId,
      title: section.title,
    })),
  }));
}

/** Ignores client-only keys so a saved view and its rebuilt editor rows compare equal. */
export function structureSnapshot(chapters: readonly EditableChapter[]): string {
  return JSON.stringify(
    chapters.map((chapter) => ({
      chapterId: chapter.chapterId ?? null,
      title: chapter.title,
      sections: chapter.sections.map((section) => ({
        sectionId: section.sectionId ?? null,
        title: section.title,
      })),
    })),
  );
}

function moved<T>(items: T[], index: number, delta: number): T[] {
  const target = index + delta;
  if (target < 0 || target >= items.length) return items;
  const copy = [...items];
  const [item] = copy.splice(index, 1);
  copy.splice(target, 0, item);
  return copy;
}

function replaceChapter(
  chapters: EditableChapter[],
  chapterKey: string,
  update: (chapter: EditableChapter) => EditableChapter,
): EditableChapter[] {
  return chapters.map((chapter) => (chapter.key === chapterKey ? update(chapter) : chapter));
}

function replaceSectionIn(
  chapters: EditableChapter[],
  chapterKey: string,
  sectionKey: string,
  update: (section: EditableSection) => EditableSection,
): EditableChapter[] {
  return replaceChapter(chapters, chapterKey, (chapter) => ({
    ...chapter,
    sections: chapter.sections.map((section) =>
      section.key === sectionKey ? update(section) : section,
    ),
  }));
}

function moveSectionBetween(
  chapters: EditableChapter[],
  chapterKey: string,
  sectionKey: string,
  targetChapterKey: string,
): EditableChapter[] {
  if (chapterKey === targetChapterKey) return chapters;
  const source = chapters.find((chapter) => chapter.key === chapterKey);
  const section = source?.sections.find((item) => item.key === sectionKey);
  if (!source || !section) return chapters;
  return chapters.map((chapter) => {
    if (chapter.key === chapterKey) {
      return {
        ...chapter,
        sections: chapter.sections.filter((item) => item.key !== sectionKey),
      };
    }
    if (chapter.key === targetChapterKey) {
      return { ...chapter, sections: [...chapter.sections, section] };
    }
    return chapter;
  });
}

function buildStructurePayload(chapters: EditableChapter[]): StructureInput[] {
  return chapters.map((chapter, chapterIndex) => ({
    ...(chapter.chapterId ? { chapterId: chapter.chapterId } : {}),
    seq: chapterIndex + 1,
    title: chapter.title.trim(),
    sections: chapter.sections.map((section, sectionIndex) => ({
      ...(section.sectionId ? { sectionId: section.sectionId } : {}),
      seq: sectionIndex + 1,
      title: section.title.trim(),
    })),
  }));
}

export function useStructureEditing(draft: CourseDraftView) {
  const [chapters, setChapters] = useState<EditableChapter[]>(() => fromDraft(draft));
  const [baseline, setBaseline] = useState(() => structureSnapshot(fromDraft(draft)));
  const dirty = structureSnapshot(chapters) !== baseline;
  const handlers: StructureHandlers = {
    updateChapter: (chapterKey, patch) =>
      setChapters((current) =>
        current.map((chapter) => (chapter.key === chapterKey ? { ...chapter, ...patch } : chapter)),
      ),
    updateSection: (chapterKey, sectionKey, patch) =>
      setChapters((current) =>
        replaceSectionIn(current, chapterKey, sectionKey, (section) => ({
          ...section,
          ...patch,
        })),
      ),
    addChapter: () =>
      setChapters((current) => [...current, { key: newKey(), title: "新章节", sections: [] }]),
    addSection: (chapterKey) =>
      setChapters((current) =>
        replaceChapter(current, chapterKey, (chapter) => ({
          ...chapter,
          sections: [...chapter.sections, { key: newKey(), title: "新小节" }],
        })),
      ),
    removeChapter: (chapterKey) =>
      setChapters((current) => current.filter((chapter) => chapter.key !== chapterKey)),
    removeSection: (chapterKey, sectionKey) =>
      setChapters((current) =>
        replaceChapter(current, chapterKey, (chapter) => ({
          ...chapter,
          sections: chapter.sections.filter((item) => item.key !== sectionKey),
        })),
      ),
    moveChapter: (chapterKey, delta) =>
      setChapters((current) =>
        moved(
          current,
          current.findIndex((row) => row.key === chapterKey),
          delta,
        ),
      ),
    moveSection: (chapterKey, sectionKey, delta) =>
      setChapters((current) =>
        replaceChapter(current, chapterKey, (chapter) => ({
          ...chapter,
          sections: moved(
            chapter.sections,
            chapter.sections.findIndex((section) => section.key === sectionKey),
            delta,
          ),
        })),
      ),
    moveSectionToChapter: (chapterKey, sectionKey, targetChapterKey) =>
      setChapters((current) =>
        moveSectionBetween(current, chapterKey, sectionKey, targetChapterKey),
      ),
  };

  function reloadFromDraft() {
    const next = fromDraft(draft);
    setChapters(next);
    setBaseline(structureSnapshot(next));
  }

  function markSaved(view: StructureView) {
    const next = fromView(view);
    setChapters(next);
    setBaseline(structureSnapshot(next));
  }

  return { chapters, setChapters, handlers, reloadFromDraft, markSaved, dirty };
}

export function useStructurePersistence({
  courseId,
  revision,
  chapters,
  markSaved,
  reloadFromDraft,
  onSaved,
  onRefresh,
}: {
  courseId: string;
  revision: number;
  chapters: EditableChapter[];
  markSaved: (view: StructureView) => void;
  reloadFromDraft: () => void;
  onSaved: (revision: number) => void;
  onRefresh: () => Promise<unknown>;
}) {
  const [busy, setBusy] = useState(false);
  const [error, setError] = useState("");
  const [conflict, setConflict] = useState(false);
  const [status, setStatus] = useState("");

  async function save() {
    if (busy) return;
    if (chapters.some((chapter) => chapter.title.trim() === "")) {
      setError("请填写所有章节标题。");
      return;
    }
    if (
      chapters.some((chapter) => chapter.sections.some((section) => section.title.trim() === ""))
    ) {
      setError("请填写所有小节标题。");
      return;
    }
    const payload = buildStructurePayload(chapters);
    setBusy(true);
    setError("");
    setStatus("");
    setConflict(false);
    try {
      const result = await courseAuthoringApi.saveDraftStructure(courseId, {
        draftRevision: revision,
        chapters: payload,
      });
      onSaved(result.draftRevision);
      markSaved(result);
      await onRefresh();
      setStatus("目录结构已保存。");
    } catch (failure) {
      if (isDraftConflict(failure)) {
        setConflict(true);
        await onRefresh();
      } else {
        setError(courseErrorMessage(failure));
      }
    } finally {
      setBusy(false);
    }
  }

  function reloadLatest() {
    reloadFromDraft();
    setConflict(false);
    setError("");
  }

  return { busy, error, conflict, status, save, reloadLatest };
}
