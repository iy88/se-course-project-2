import { useQuery } from "@tanstack/react-query";
import { useEffect, useMemo, useState } from "react";
import {
  courseAuthoringApi,
  type CourseDraftTaxonomyUpdate,
  type CourseDraftTaxonomyView,
  type CourseTaxonomyEntry,
  type CourseTaxonomyTarget,
} from "./api";
import { courseErrorMessage, isDraftConflict } from "./messages";

export type NewTag = { clientRef: string; name: string };

export type TaxonomyBaseline = {
  selectedCategoryId: string;
  selectedTagIds: string[];
  renameCategoryName: string;
  renameTags: Record<string, string>;
};

export type TaxonomySelections = {
  initialized: boolean;
  dirty: boolean;
  selectedCategoryId: string;
  setSelectedCategoryId: (value: string) => void;
  selectedTagIds: string[];
  newCategoryName: string;
  setNewCategoryName: (value: string) => void;
  newTags: NewTag[];
  tagDraftName: string;
  setTagDraftName: (value: string) => void;
  renameCategoryName: string;
  setRenameCategoryName: (value: string) => void;
  renameTags: Record<string, string>;
  updateRenameTag: (tagId: string, value: string) => void;
  viewEntries: CourseTaxonomyEntry[];
  applyView: (view: CourseDraftTaxonomyView) => void;
  toggleTag: (tagId: string) => void;
  addNewTag: () => void;
  removeNewTag: (clientRef: string) => void;
  clearNewDrafts: () => void;
};

function sameIdSet(left: readonly string[], right: readonly string[]): boolean {
  if (left.length !== right.length) return false;
  const sortedLeft = [...left].sort();
  const sortedRight = [...right].sort();
  return sortedLeft.every((value, index) => value === sortedRight[index]);
}

function sameRenameValues(left: Record<string, string>, right: Record<string, string>): boolean {
  const keys = new Set([...Object.keys(left), ...Object.keys(right)]);
  for (const key of keys) {
    if ((left[key] ?? "") !== (right[key] ?? "")) return false;
  }
  return true;
}

export function isTaxonomyDirty(state: {
  initialized: boolean;
  selectedCategoryId: string;
  selectedTagIds: string[];
  newCategoryName: string;
  newTags: NewTag[];
  tagDraftName: string;
  renameCategoryName: string;
  renameTags: Record<string, string>;
  baseline: TaxonomyBaseline;
}): boolean {
  if (!state.initialized) return false;
  if (state.selectedCategoryId !== state.baseline.selectedCategoryId) return true;
  if (!sameIdSet(state.selectedTagIds, state.baseline.selectedTagIds)) return true;
  if (state.newCategoryName !== "" || state.newTags.length > 0 || state.tagDraftName !== "") {
    return true;
  }
  if (state.renameCategoryName !== state.baseline.renameCategoryName) return true;
  return !sameRenameValues(state.renameTags, state.baseline.renameTags);
}

export type TaxonomyChoices = {
  categoryChoices: CourseTaxonomyEntry[];
  tagChoices: CourseTaxonomyEntry[];
  entryMap: Map<string, CourseTaxonomyEntry>;
};

type ViewQueryLike = { data: CourseDraftTaxonomyView | undefined };

type PersistenceParams = {
  courseId: string;
  revision: number;
  viewQuery: {
    refetch: () => Promise<{ data?: CourseDraftTaxonomyView }>;
  };
  optionsQuery: { refetch: () => unknown };
  selections: TaxonomySelections;
  entryMap: Map<string, CourseTaxonomyEntry>;
  onSaved: (revision: number) => void;
  onRefresh: () => Promise<unknown>;
};

export function mergeEntries(
  primary: CourseTaxonomyEntry[],
  extra: CourseTaxonomyEntry[],
): CourseTaxonomyEntry[] {
  const map = new Map<string, CourseTaxonomyEntry>();
  for (const entry of primary) map.set(entry.id, entry);
  for (const entry of extra) map.set(entry.id, entry);
  return [...map.values()];
}

function buildCategoryTarget(
  newCategoryName: string,
  categoryEntry: CourseTaxonomyEntry | undefined,
): {
  target: CourseTaxonomyTarget | null;
  newCategory: CourseDraftTaxonomyUpdate["newCategory"];
} {
  if (newCategoryName.trim() !== "") {
    const clientRef = crypto.randomUUID();
    return {
      target: { clientRef },
      newCategory: { clientRef, name: newCategoryName.trim() },
    };
  }
  if (categoryEntry) {
    return { target: { directoryId: categoryEntry.id }, newCategory: null };
  }
  return { target: null, newCategory: null };
}

function buildTagPayloads(
  selectedTagIds: string[],
  entryMap: Map<string, CourseTaxonomyEntry>,
  newTags: NewTag[],
): {
  tagTargets: CourseTaxonomyTarget[];
  newTagPayload: CourseDraftTaxonomyUpdate["newTags"];
} {
  const tagTargets: CourseTaxonomyTarget[] = [];
  for (const tagId of selectedTagIds) {
    const entry = entryMap.get(tagId);
    if (entry) tagTargets.push({ directoryId: entry.id });
  }
  const newTagPayload: CourseDraftTaxonomyUpdate["newTags"] = [];
  for (const tag of newTags) {
    const name = tag.name.trim();
    if (name === "") continue;
    tagTargets.push({ clientRef: tag.clientRef });
    newTagPayload.push({ clientRef: tag.clientRef, name });
  }
  return { tagTargets, newTagPayload };
}

function buildRenameCategory(
  categoryEntry: CourseTaxonomyEntry | undefined,
  renameCategoryName: string,
): CourseDraftTaxonomyUpdate["renameCategory"] {
  if (
    categoryEntry &&
    categoryEntry.status === "ACTIVE" &&
    renameCategoryName.trim() !== "" &&
    renameCategoryName.trim() !== categoryEntry.name
  ) {
    return {
      directoryId: categoryEntry.id,
      expectedDirectoryRevision: categoryEntry.directoryRevision,
      name: renameCategoryName.trim(),
    };
  }
  return null;
}

function buildRenameTags(
  selectedTagIds: string[],
  entryMap: Map<string, CourseTaxonomyEntry>,
  renameTags: Record<string, string>,
): CourseDraftTaxonomyUpdate["renameTags"] {
  const payload: CourseDraftTaxonomyUpdate["renameTags"] = [];
  for (const tagId of selectedTagIds) {
    const entry = entryMap.get(tagId);
    const proposedName = renameTags[tagId]?.trim() ?? "";
    if (entry && entry.status === "ACTIVE" && proposedName !== "" && proposedName !== entry.name) {
      payload.push({
        directoryId: entry.id,
        expectedDirectoryRevision: entry.directoryRevision,
        name: proposedName,
      });
    }
  }
  return payload;
}

export function buildTaxonomyUpdate({
  revision,
  selections,
  entryMap,
}: {
  revision: number;
  selections: TaxonomySelections;
  entryMap: Map<string, CourseTaxonomyEntry>;
}): CourseDraftTaxonomyUpdate {
  const categoryEntry = selections.selectedCategoryId
    ? entryMap.get(selections.selectedCategoryId)
    : undefined;
  const category = buildCategoryTarget(selections.newCategoryName, categoryEntry);
  const tagPayloads = buildTagPayloads(selections.selectedTagIds, entryMap, selections.newTags);
  const renameCategory = buildRenameCategory(categoryEntry, selections.renameCategoryName);
  const renameTags = buildRenameTags(selections.selectedTagIds, entryMap, selections.renameTags);
  return {
    draftRevision: revision,
    category: category.target,
    tags: tagPayloads.tagTargets,
    newCategory: category.newCategory,
    newTags: tagPayloads.newTagPayload,
    renameCategory,
    renameTags,
  };
}

export function useTaxonomyQueries(courseId: string, enabled = true) {
  const viewQuery = useQuery({
    queryKey: ["protected", "course-authoring", "taxonomy", courseId],
    queryFn: () => courseAuthoringApi.getDraftTaxonomy(courseId),
    enabled,
    retry: false,
  });
  const optionsQuery = useQuery({
    queryKey: ["protected", "course-authoring", "taxonomy-options"],
    queryFn: async () => {
      const [categories, tags] = await Promise.all([
        courseAuthoringApi.listTaxonomy("category", { size: 100 }),
        courseAuthoringApi.listTaxonomy("tag", { size: 100 }),
      ]);
      return { categories: categories.items, tags: tags.items };
    },
    enabled,
    retry: false,
  });
  return { viewQuery, optionsQuery };
}

export function useTaxonomySelections(viewQuery: ViewQueryLike): TaxonomySelections {
  const [initialized, setInitialized] = useState(false);
  const [selectedCategoryId, setSelectedCategoryId] = useState("");
  const [selectedTagIds, setSelectedTagIds] = useState<string[]>([]);
  const [newCategoryName, setNewCategoryName] = useState("");
  const [newTags, setNewTags] = useState<NewTag[]>([]);
  const [tagDraftName, setTagDraftName] = useState("");
  const [renameCategoryName, setRenameCategoryName] = useState("");
  const [renameTags, setRenameTags] = useState<Record<string, string>>({});
  const [viewEntries, setViewEntries] = useState<CourseTaxonomyEntry[]>([]);
  const [baseline, setBaseline] = useState<TaxonomyBaseline>({
    selectedCategoryId: "",
    selectedTagIds: [],
    renameCategoryName: "",
    renameTags: {},
  });

  function applyView(view: CourseDraftTaxonomyView) {
    const selectedCategoryId = view.category?.id ?? "";
    const selectedTagIds = view.tags.map((tag) => tag.id);
    const renameCategoryName = view.renameCategory?.name ?? "";
    const nextRenameTags = Object.fromEntries(
      view.renameTags.map((rename) => [rename.directoryId, rename.name]),
    );
    setSelectedCategoryId(selectedCategoryId);
    setSelectedTagIds(selectedTagIds);
    setRenameCategoryName(renameCategoryName);
    setRenameTags(nextRenameTags);
    setBaseline({
      selectedCategoryId,
      selectedTagIds,
      renameCategoryName,
      renameTags: nextRenameTags,
    });
    setViewEntries([...(view.category ? [view.category] : []), ...view.tags]);
    setInitialized(true);
  }

  useEffect(() => {
    if (!initialized && viewQuery.data) {
      applyView(viewQuery.data);
    }
  }, [initialized, viewQuery.data]);

  function toggleTag(tagId: string) {
    setSelectedTagIds((current) =>
      current.includes(tagId) ? current.filter((id) => id !== tagId) : [...current, tagId],
    );
  }

  function addNewTag() {
    const name = tagDraftName.trim();
    if (name === "") return;
    setNewTags((current) => [...current, { clientRef: crypto.randomUUID(), name }]);
    setTagDraftName("");
  }

  function removeNewTag(clientRef: string) {
    setNewTags((current) => current.filter((tag) => tag.clientRef !== clientRef));
  }

  function updateRenameTag(tagId: string, value: string) {
    setRenameTags((current) => ({ ...current, [tagId]: value }));
  }

  function clearNewDrafts() {
    setNewCategoryName("");
    setNewTags([]);
    setTagDraftName("");
  }

  const dirty = isTaxonomyDirty({
    initialized,
    selectedCategoryId,
    selectedTagIds,
    newCategoryName,
    newTags,
    tagDraftName,
    renameCategoryName,
    renameTags,
    baseline,
  });

  return {
    initialized,
    dirty,
    selectedCategoryId,
    setSelectedCategoryId,
    selectedTagIds,
    newCategoryName,
    setNewCategoryName,
    newTags,
    tagDraftName,
    setTagDraftName,
    renameCategoryName,
    setRenameCategoryName,
    renameTags,
    updateRenameTag,
    viewEntries,
    applyView,
    toggleTag,
    addNewTag,
    removeNewTag,
    clearNewDrafts,
  };
}

export function useTaxonomyChoices(
  options: { categories: CourseTaxonomyEntry[]; tags: CourseTaxonomyEntry[] } | undefined,
  view: CourseDraftTaxonomyView | undefined,
  viewEntries: CourseTaxonomyEntry[],
): TaxonomyChoices {
  const categoryChoices = useMemo(
    () => mergeEntries(options?.categories ?? [], view?.category ? [view.category] : []),
    [options, view],
  );
  const tagChoices = useMemo(
    () => mergeEntries(options?.tags ?? [], view?.tags ?? []),
    [options, view],
  );
  const entryMap = useMemo(() => {
    const map = new Map<string, CourseTaxonomyEntry>();
    for (const entry of [...categoryChoices, ...tagChoices, ...viewEntries]) {
      map.set(entry.id, entry);
    }
    return map;
  }, [categoryChoices, tagChoices, viewEntries]);
  return { categoryChoices, tagChoices, entryMap };
}

export function useTaxonomyPersistence({
  courseId,
  revision,
  viewQuery,
  optionsQuery,
  selections,
  entryMap,
  onSaved,
  onRefresh,
}: PersistenceParams) {
  const [busy, setBusy] = useState(false);
  const [error, setError] = useState("");
  const [conflict, setConflict] = useState(false);
  const [status, setStatus] = useState("");

  async function save() {
    if (busy) return;
    if (selections.newTags.some((tag) => tag.name.trim() === "")) {
      setError("请填写新建标签名称。");
      return;
    }
    const body = buildTaxonomyUpdate({ revision, selections, entryMap });
    setBusy(true);
    setError("");
    setStatus("");
    setConflict(false);
    try {
      const saved = await courseAuthoringApi.saveDraftTaxonomy(courseId, body);
      selections.applyView(saved);
      selections.clearNewDrafts();
      onSaved(saved.draftRevision);
      setStatus("分类与标签已保存。");
      void optionsQuery.refetch();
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

  async function reloadLatest() {
    const [view] = await Promise.all([viewQuery.refetch(), onRefresh()]);
    if (view.data) {
      selections.applyView(view.data);
      selections.clearNewDrafts();
    }
    setConflict(false);
    setError("");
  }

  return { busy, error, conflict, status, save, reloadLatest };
}
