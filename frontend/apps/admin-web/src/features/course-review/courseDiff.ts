import type { FrozenCourseReviewDetails } from "./api";

export type ReviewCandidate = NonNullable<FrozenCourseReviewDetails["candidate"]>;
export type SnapshotContent = ReviewCandidate["content"];
export type SnapshotSection = SnapshotContent["sections"][number];
export type SnapshotBinding = ReviewCandidate["bindings"][number];
export type SnapshotChapter = SnapshotContent["chapters"][number];
export type ReviewTaxonomy = NonNullable<FrozenCourseReviewDetails["taxonomy"]>;

export type LineDiffRow = { kind: "SAME" | "ADDED" | "REMOVED"; text: string };

export type SectionDiff = {
  sectionId: string;
  title: string;
  chapterTitle: string;
  kind: "ADDED" | "REMOVED" | "MODIFIED" | "UNCHANGED";
  notes: string[];
  bodyChanged: boolean;
  bodyRows: LineDiffRow[];
  referenceChanges: string[];
  after: SnapshotSection | null;
  afterChapterTitle: string;
};

export type ReviewDiff = {
  courseChanges: string[];
  chapterChanges: string[];
  sectionDiffs: SectionDiff[];
  bindingChanges: string[];
  taxonomyChanges: string[];
  hasChanges: boolean;
};

function buildLcsTable(left: string[], right: string[]): number[][] {
  const table = Array.from({ length: left.length + 1 }, () =>
    Array<number>(right.length + 1).fill(0),
  );
  for (let i = left.length - 1; i >= 0; i -= 1) {
    for (let j = right.length - 1; j >= 0; j -= 1) {
      table[i][j] =
        left[i] === right[j] ? table[i + 1][j + 1] + 1 : Math.max(table[i + 1][j], table[i][j + 1]);
    }
  }
  return table;
}

function rawLines(value: string): string[] {
  const normalized = value.replace(/\r\n?/gu, "\n");
  return normalized === "" ? [] : normalized.split("\n");
}

export function computeLineDiff(before: string, after: string): LineDiffRow[] {
  const left = rawLines(before);
  const right = rawLines(after);
  const table = buildLcsTable(left, right);
  const rows: LineDiffRow[] = [];
  let i = 0;
  let j = 0;
  while (i < left.length || j < right.length) {
    if (i < left.length && j < right.length && left[i] === right[j]) {
      rows.push({ kind: "SAME", text: left[i] });
      i += 1;
      j += 1;
    } else if (j < right.length && (i === left.length || table[i][j + 1] >= table[i + 1][j])) {
      rows.push({ kind: "ADDED", text: right[j] });
      j += 1;
    } else {
      rows.push({ kind: "REMOVED", text: left[i] });
      i += 1;
    }
  }
  return rows;
}

function chapterTitleMap(chapters: SnapshotChapter[] | undefined): Map<string, string> {
  return new Map((chapters ?? []).map((chapter) => [chapter.chapterId, chapter.title]));
}

function compareChapters(previous: SnapshotContent | null, next: SnapshotContent | null): string[] {
  const before = chapterTitleMap(previous?.chapters);
  const after = chapterTitleMap(next?.chapters);
  const changes: string[] = [];
  for (const chapter of previous?.chapters ?? []) {
    if (!after.has(chapter.chapterId)) changes.push(`删除章节「${chapter.title}」`);
  }
  for (const chapter of next?.chapters ?? []) {
    const oldTitle = before.get(chapter.chapterId);
    if (oldTitle === undefined) {
      changes.push(`新增章节「${chapter.title}」`);
    } else if (oldTitle !== chapter.title) {
      changes.push(`章节改名「${oldTitle}」→「${chapter.title}」`);
    }
    const oldSeq = previous?.chapters.find((item) => item.chapterId === chapter.chapterId)?.seq;
    if (oldSeq !== undefined && oldSeq !== chapter.seq) {
      changes.push(`章节顺序调整：「${chapter.title}」第 ${oldSeq} → 第 ${chapter.seq} 位`);
    }
  }
  return changes;
}

function compareReferences(before: SnapshotSection | undefined, after: SnapshotSection): string[] {
  const changes: string[] = [];
  const oldRefs = new Map((before?.references ?? []).map((ref) => [ref.referenceId, ref]));
  const newRefs = new Map(after.references.map((ref) => [ref.referenceId, ref]));
  for (const [id, ref] of newRefs) {
    const old = oldRefs.get(id);
    if (!old) {
      changes.push(`新增引用 ${id.slice(0, 8)}（${ref.displayMode}）`);
    } else if (old.displayMode !== ref.displayMode) {
      changes.push(`引用 ${id.slice(0, 8)} 展示方式 ${old.displayMode} → ${ref.displayMode}`);
    }
  }
  for (const id of oldRefs.keys()) {
    if (!newRefs.has(id)) changes.push(`移除引用 ${id.slice(0, 8)}`);
  }
  return changes;
}

type SectionContext = {
  afterChapters: Map<string, string>;
  previousChapters: Map<string, string>;
};

function sectionNotes(
  before: SnapshotSection | undefined,
  after: SnapshotSection,
  context: SectionContext,
): string[] {
  if (!before) return ["新增小节"];
  const notes: string[] = [];
  if (before.title !== after.title) notes.push(`标题「${before.title}」→「${after.title}」`);
  if (before.chapterId !== after.chapterId) {
    const from = context.previousChapters.get(before.chapterId) ?? before.chapterId;
    const to = context.afterChapters.get(after.chapterId) ?? after.chapterId;
    notes.push(`移动章节：${from} → ${to}`);
  }
  if (before.seq !== after.seq) notes.push(`顺序 ${before.seq} → ${after.seq}`);
  if (before.bodyMarkdown !== after.bodyMarkdown) notes.push("正文已修改");
  return notes;
}

function sectionKind(
  before: SnapshotSection | undefined,
  notes: string[],
  bodyChanged: boolean,
  referenceChanges: string[],
): SectionDiff["kind"] {
  if (!before) return "ADDED";
  if (notes.length > 0 || bodyChanged || referenceChanges.length > 0) return "MODIFIED";
  return "UNCHANGED";
}

function compareSection(
  before: SnapshotSection | undefined,
  after: SnapshotSection,
  context: SectionContext,
): SectionDiff {
  const notes = sectionNotes(before, after, context);
  const bodyChanged = !before || before.bodyMarkdown !== after.bodyMarkdown;
  const referenceChanges = compareReferences(before, after);
  const chapterTitle = context.afterChapters.get(after.chapterId) ?? after.chapterId;
  return {
    sectionId: after.sectionId,
    title: after.title,
    chapterTitle,
    kind: sectionKind(before, notes, bodyChanged, referenceChanges),
    notes,
    bodyChanged,
    bodyRows: bodyChanged ? computeLineDiff(before?.bodyMarkdown ?? "", after.bodyMarkdown) : [],
    referenceChanges,
    after,
    afterChapterTitle: chapterTitle,
  };
}

function compareSections(
  previous: SnapshotContent | null,
  next: SnapshotContent | null,
): SectionDiff[] {
  const beforeSections = previous?.sections ?? [];
  const afterSections = next?.sections ?? [];
  const beforeById = new Map(beforeSections.map((section) => [section.sectionId, section]));
  const afterIds = new Set(afterSections.map((section) => section.sectionId));
  const afterChapters = chapterTitleMap(next?.chapters);
  const previousChapters = chapterTitleMap(previous?.chapters);
  const diffs: SectionDiff[] = afterSections.map((section) =>
    compareSection(beforeById.get(section.sectionId), section, { afterChapters, previousChapters }),
  );
  for (const section of beforeSections) {
    if (afterIds.has(section.sectionId)) continue;
    const bodyRows = computeLineDiff(section.bodyMarkdown, "");
    diffs.push({
      sectionId: section.sectionId,
      title: section.title,
      chapterTitle: previousChapters.get(section.chapterId) ?? section.chapterId,
      kind: "REMOVED",
      notes: ["移除小节"],
      bodyChanged: section.bodyMarkdown !== "",
      bodyRows,
      referenceChanges: section.references.map(
        (ref) => `移除引用 ${ref.referenceId.slice(0, 8)}（${ref.displayMode}）`,
      ),
      after: null,
      afterChapterTitle: previousChapters.get(section.chapterId) ?? section.chapterId,
    });
  }
  return diffs;
}

function bindingKey(binding: SnapshotBinding): string {
  return `${binding.targetType}|${binding.targetId ?? ""}|${binding.materialId}`;
}

function bindingTargetLabel(binding: SnapshotBinding, sections: Map<string, string>): string {
  if (binding.targetType === "COURSE") return "课程级";
  if (binding.targetId === null) return "小节「目标小节缺失」";
  const title = sections.get(binding.targetId);
  return `小节「${title ?? binding.targetId}」`;
}

function compareBinding(
  before: SnapshotBinding,
  after: SnapshotBinding,
  sections: Map<string, string>,
): string[] {
  const notes: string[] = [];
  const label = bindingTargetLabel(after, sections);
  if (before.materialName !== after.materialName) {
    notes.push(`资料名称「${before.materialName}」→「${after.materialName}」`);
  }
  if ((before.versionLabel ?? "") !== (after.versionLabel ?? "")) {
    notes.push(`版本「${before.versionLabel ?? "未标注"}」→「${after.versionLabel ?? "未标注"}」`);
  }
  if (before.openable !== after.openable) {
    notes.push(after.openable ? "资料恢复可打开" : "资料当前不可打开");
  }
  return notes.map((note) => `${label}：${note}`);
}

function compareBindings(
  previous: SnapshotContent | null,
  next: SnapshotContent | null,
  previousBindings: SnapshotBinding[] | undefined,
  nextBindings: SnapshotBinding[] | undefined,
): string[] {
  const sections = new Map<string, string>();
  for (const section of [...(previous?.sections ?? []), ...(next?.sections ?? [])]) {
    sections.set(section.sectionId, section.title);
  }
  const oldMap = new Map((previousBindings ?? []).map((binding) => [bindingKey(binding), binding]));
  const newMap = new Map((nextBindings ?? []).map((binding) => [bindingKey(binding), binding]));
  const changes: string[] = [];
  for (const [key, binding] of newMap) {
    const old = oldMap.get(key);
    const label = bindingTargetLabel(binding, sections);
    if (!old) {
      changes.push(`新增资料绑定：${label}「${binding.materialName}」`);
      continue;
    }
    changes.push(...compareBinding(old, binding, sections));
  }
  for (const [key, binding] of oldMap) {
    if (!newMap.has(key)) {
      changes.push(
        `移除资料绑定：${bindingTargetLabel(binding, sections)}「${binding.materialName}」`,
      );
    }
  }
  return changes;
}

function taxonomyEntryLabel(entry: ReviewTaxonomy["category"]): string {
  if (!entry) return "未设置";
  return `${entry.name}（${entry.status}）`;
}

function compareTaxonomy(
  previous: ReviewTaxonomy | null | undefined,
  next: ReviewTaxonomy | null | undefined,
): string[] {
  if (!next) {
    return previous ? ["分类与标签已清空"] : [];
  }
  if (!previous) return describeFirstTaxonomy(next);
  const changes: string[] = [];
  compareCategory(previous, next, changes);
  compareTags(previous, next, changes);
  appendRenameNotes(next, changes);
  return changes;
}

function describeFirstTaxonomy(taxonomy: ReviewTaxonomy): string[] {
  const changes: string[] = [];
  if (taxonomy.category) changes.push(`新增主分类：${taxonomyEntryLabel(taxonomy.category)}`);
  for (const tag of taxonomy.tags) changes.push(`新增标签：${taxonomyEntryLabel(tag)}`);
  appendRenameNotes(taxonomy, changes);
  return changes;
}

function compareCategory(previous: ReviewTaxonomy, next: ReviewTaxonomy, changes: string[]): void {
  const before = previous.category;
  const after = next.category;
  if (!before && after) {
    changes.push(`新增主分类：${taxonomyEntryLabel(after)}`);
  } else if (before && !after) {
    changes.push(`移除主分类：${before.name}`);
  } else if (before && after && before.id !== after.id) {
    changes.push(`更换主分类：「${before.name}」→「${after.name}」`);
  } else if (before && after && before.name !== after.name) {
    changes.push(`主分类改名：「${before.name}」→「${after.name}」`);
  }
}

function compareTags(previous: ReviewTaxonomy, next: ReviewTaxonomy, changes: string[]): void {
  const before = new Map(previous.tags.map((tag) => [tag.id, tag]));
  const after = new Map(next.tags.map((tag) => [tag.id, tag]));
  for (const [id, tag] of after) {
    const old = before.get(id);
    if (!old) changes.push(`新增标签：${taxonomyEntryLabel(tag)}`);
    else if (old.name !== tag.name) changes.push(`标签改名：「${old.name}」→「${tag.name}」`);
  }
  for (const [id, tag] of before) {
    if (!after.has(id)) changes.push(`移除标签：${tag.name}`);
  }
}

function appendRenameNotes(taxonomy: ReviewTaxonomy, changes: string[]): void {
  if (taxonomy.renameCategory) {
    const current = taxonomy.category?.name ?? "当前分类";
    changes.push(
      `分类改名提案：「${current}」→「${taxonomy.renameCategory.name}」（影响所有绑定该分类的课程）`,
    );
  }
  for (const rename of taxonomy.renameTags) {
    const current = taxonomy.tags.find((tag) => tag.id === rename.directoryId)?.name ?? "当前标签";
    changes.push(`标签改名提案：「${current}」→「${rename.name}」`);
  }
}

function coverMarker(cover: string | null | undefined): string {
  if (!cover) return "";
  try {
    const url = new URL(cover, "https://review.invalid");
    return url.searchParams.get("v") ?? url.pathname;
  } catch {
    return cover;
  }
}

function compareCourseMeta(
  previousContent: SnapshotContent | null,
  nextContent: SnapshotContent | null,
): string[] {
  if (!previousContent && nextContent) {
    return [
      `首次上线或重新上线：「${nextContent.name}」`,
      ...(nextContent.cover ? ["已设置课程封面"] : []),
    ];
  }
  if (previousContent && !nextContent) return [`下线申请：移除「${previousContent.name}」`];
  if (!previousContent || !nextContent) return [];
  const changes: string[] = [];
  if (previousContent.name !== nextContent.name) {
    changes.push(`课程名称「${previousContent.name}」→「${nextContent.name}」`);
  }
  if (previousContent.intro !== nextContent.intro) {
    changes.push(
      `课程简介已修改：\n- ${previousContent.intro || "（空）"}\n+ ${nextContent.intro || "（空）"}`,
    );
  }
  const coverChange = describeCoverChange(previousContent.cover, nextContent.cover);
  if (coverChange) changes.push(coverChange);
  return changes;
}

function describeCoverChange(
  previousCover: string | null | undefined,
  nextCover: string | null | undefined,
): string | null {
  const before = coverMarker(previousCover);
  const after = coverMarker(nextCover);
  if (before === after) return null;
  if (!before) return "新增课程封面";
  if (!after) return "移除课程封面";
  return "更换课程封面";
}

function hasAnyDiff(diff: ReviewDiff): boolean {
  if (diff.courseChanges.length > 0 || diff.chapterChanges.length > 0) return true;
  if (diff.bindingChanges.length > 0 || diff.taxonomyChanges.length > 0) return true;
  return diff.sectionDiffs.some((section) => section.kind !== "UNCHANGED");
}

export function computeReviewDiff(details: FrozenCourseReviewDetails): ReviewDiff {
  const previousContent = details.previous?.content ?? null;
  const nextContent = details.candidate?.content ?? null;
  const diff = {
    courseChanges: compareCourseMeta(previousContent, nextContent),
    chapterChanges: compareChapters(previousContent, nextContent),
    sectionDiffs: compareSections(previousContent, nextContent),
    bindingChanges: compareBindings(
      previousContent,
      nextContent,
      details.previous?.bindings,
      details.candidate?.bindings,
    ),
    taxonomyChanges: compareTaxonomy(details.previous?.taxonomy, details.taxonomy),
    hasChanges: false,
  };
  return { ...diff, hasChanges: hasAnyDiff(diff) };
}
