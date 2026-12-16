import { useQuery } from "@tanstack/react-query";
import { useCallback, useEffect, useMemo, useRef, useState } from "react";
import {
  courseAuthoringApi,
  type CourseDraftBindingView,
  type CourseDraftBindingsUpdate,
  type CourseDraftView,
  type PickerMaterialRow,
  type SectionMaterialReference,
} from "./api";
import { courseErrorMessage, isDraftConflict } from "./messages";
import { checkWysiwygMarkdown, type WysiwygSafety } from "./sectionWysiwygSafety";

export type BodyEditorMode = "wysiwyg" | "source" | "preview";

export type BodyConflict = {
  latestBodyMarkdown: string;
  latestReferences: SectionMaterialReference[];
  latestRevision: number;
};

export type MaterialMediaMeta = { fileName: string; mediaType: string };

export function appendMarker(current: string, referenceId: string): string {
  const prefix = current === "" || current.endsWith("\n") ? current : `${current}\n`;
  return `${prefix}::material{ref="${referenceId}"}\n`;
}

export function updateReferenceMode(
  current: SectionMaterialReference[],
  referenceId: string,
  displayMode: SectionMaterialReference["displayMode"],
): SectionMaterialReference[] {
  return current.map((reference) =>
    reference.referenceId === referenceId ? { ...reference, displayMode } : reference,
  );
}

export function defaultDisplayMode(mediaType: string): SectionMaterialReference["displayMode"] {
  if (mediaType.startsWith("image/")) return "IMAGE";
  if (mediaType === "application/pdf") return "PDF";
  return "DOWNLOAD";
}

function toBindingInput(
  binding: CourseDraftBindingView,
): CourseDraftBindingsUpdate["bindings"][number] {
  return binding.targetType === "COURSE"
    ? { targetType: "COURSE", materialId: binding.materialId }
    : {
        targetType: "SECTION",
        targetId: binding.targetId ?? "",
        materialId: binding.materialId,
      };
}

function hasSectionBinding(
  bindings: CourseDraftBindingView[],
  sectionId: string,
  materialId: string,
): boolean {
  return bindings.some(
    (binding) =>
      binding.targetType === "SECTION" &&
      binding.targetId === sectionId &&
      binding.materialId === materialId,
  );
}

function useSectionBodyQuery(courseId: string, sectionId: string) {
  return useQuery({
    queryKey: ["protected", "course-authoring", "section-body", courseId, sectionId],
    queryFn: () => courseAuthoringApi.getDraftSectionBody(courseId, sectionId),
    retry: false,
    staleTime: 0,
  });
}

type EditorInput = {
  courseId: string;
  sectionId: string;
  draft: CourseDraftView;
  onSaved: (revision: number) => void;
  onRefresh: () => Promise<unknown>;
};

type EditingInput = Pick<EditorInput, "courseId" | "sectionId" | "onSaved"> & {
  wysiwygSafety: WysiwygSafety;
};

function sameReferences(
  left: SectionMaterialReference[],
  right: SectionMaterialReference[],
): boolean {
  if (left.length !== right.length) return false;
  const rightIds = new Map(right.map((reference) => [reference.referenceId, reference]));
  return left.every((reference) => {
    const other = rightIds.get(reference.referenceId);
    return (
      other !== undefined &&
      other.logicalFileId === reference.logicalFileId &&
      other.displayMode === reference.displayMode
    );
  });
}

export function isSectionDirty(state: {
  loadedRevision: number | null;
  bodyMarkdown: string;
  baseBodyMarkdown: string;
  references: SectionMaterialReference[];
  baseReferences: SectionMaterialReference[];
}): boolean {
  if (state.loadedRevision === null) return false;
  return (
    state.bodyMarkdown !== state.baseBodyMarkdown ||
    !sameReferences(state.references, state.baseReferences)
  );
}

function syncReferenceList(
  current: SectionMaterialReference[],
  presentIds: readonly string[],
  known: Map<string, SectionMaterialReference>,
): SectionMaterialReference[] {
  const present = new Set(presentIds);
  let changed = false;
  const next = current.filter((reference) => {
    if (present.has(reference.referenceId)) return true;
    changed = true;
    return false;
  });
  const nextIds = new Set(next.map((reference) => reference.referenceId));
  for (const referenceId of presentIds) {
    if (nextIds.has(referenceId)) continue;
    const knownReference = known.get(referenceId);
    if (!knownReference) continue;
    next.push({ ...knownReference });
    nextIds.add(referenceId);
    changed = true;
  }
  return changed ? next : current;
}

function useBodyState(courseId: string, sectionId: string, draft: CourseDraftView) {
  const bodyQuery = useSectionBodyQuery(courseId, sectionId);
  const [bodyMarkdown, setBodyMarkdown] = useState("");
  const [references, setReferences] = useState<SectionMaterialReference[]>([]);
  const [baseBodyMarkdown, setBaseBodyMarkdown] = useState("");
  const [baseReferences, setBaseReferences] = useState<SectionMaterialReference[]>([]);
  const [loadedRevision, setLoadedRevision] = useState<number | null>(null);
  const [persistedIds, setPersistedIds] = useState<Set<string>>(new Set());
  const [syncConflict, setSyncConflict] = useState<BodyConflict | null>(null);
  const [mediaByRef, setMediaByRef] = useState<Record<string, MaterialMediaMeta>>({});
  const [localBindings, setLocalBindings] = useState<CourseDraftBindingView[]>(draft.bindings);
  const knownReferencesRef = useRef(new Map<string, SectionMaterialReference>());

  useEffect(() => {
    const data = bodyQuery.data;
    if (!data) return;
    if (loadedRevision === null) {
      setBodyMarkdown(data.bodyMarkdown);
      setReferences(data.references);
      setBaseBodyMarkdown(data.bodyMarkdown);
      setBaseReferences(data.references);
      setLoadedRevision(data.draftRevision);
      setPersistedIds(new Set(data.references.map((reference) => reference.referenceId)));
      return;
    }
    if (data.draftRevision <= loadedRevision) return;
    const serverUnchanged =
      data.bodyMarkdown === baseBodyMarkdown && sameReferences(data.references, baseReferences);
    const localClean =
      bodyMarkdown === baseBodyMarkdown && sameReferences(references, baseReferences);
    if (serverUnchanged) {
      setBaseBodyMarkdown(data.bodyMarkdown);
      setBaseReferences(data.references);
      setLoadedRevision(data.draftRevision);
      return;
    }
    if (localClean) {
      setBodyMarkdown(data.bodyMarkdown);
      setReferences(data.references);
      setBaseBodyMarkdown(data.bodyMarkdown);
      setBaseReferences(data.references);
      setLoadedRevision(data.draftRevision);
      setPersistedIds(new Set(data.references.map((reference) => reference.referenceId)));
      return;
    }
    setSyncConflict({
      latestBodyMarkdown: data.bodyMarkdown,
      latestReferences: data.references,
      latestRevision: data.draftRevision,
    });
  }, [bodyQuery.data]);

  useEffect(() => {
    setLocalBindings(draft.bindings);
  }, [draft.bindings]);

  useEffect(() => {
    for (const reference of references) {
      knownReferencesRef.current.set(reference.referenceId, reference);
    }
  }, [references]);

  function rememberReference(reference: SectionMaterialReference) {
    knownReferencesRef.current.set(reference.referenceId, reference);
  }

  function syncReferencesFromMaterialNodes(presentIds: readonly string[]) {
    setReferences((current) => syncReferenceList(current, presentIds, knownReferencesRef.current));
  }

  return {
    bodyQuery,
    bodyMarkdown,
    setBodyMarkdown,
    references,
    setReferences,
    baseBodyMarkdown,
    setBaseBodyMarkdown,
    baseReferences,
    setBaseReferences,
    loadedRevision,
    setLoadedRevision,
    persistedIds,
    setPersistedIds,
    syncConflict,
    setSyncConflict,
    mediaByRef,
    setMediaByRef,
    localBindings,
    setLocalBindings,
    rememberReference,
    syncReferencesFromMaterialNodes,
  };
}

type BodyState = ReturnType<typeof useBodyState>;
type EditorActions = {
  state: BodyState;
  mode: BodyEditorMode;
  setMode: (mode: BodyEditorMode) => void;
  busy: boolean;
  error: string;
  setError: (message: string) => void;
  status: string;
  setStatus: (message: string) => void;
  conflict: BodyConflict | null;
  pickerOpen: boolean;
  setPickerOpen: (open: boolean) => void;
  save: () => Promise<void>;
  enterConflict: () => Promise<void>;
  addMaterial: (
    material: PickerMaterialRow,
    insertNode?: (referenceId: string) => boolean,
  ) => Promise<void>;
  resolveDiscard: () => void;
  resolveMerge: () => void;
  insertMarker: (referenceId: string, insertNode?: (referenceId: string) => boolean) => void;
  changeDisplayMode: (
    referenceId: string,
    displayMode: SectionMaterialReference["displayMode"],
  ) => void;
  wysiwygSafety: WysiwygSafety;
};

type BodyNotices = {
  error: string;
  setError: (message: string) => void;
  status: string;
  setStatus: (message: string) => void;
};

function useBodyNotices(): BodyNotices {
  const [error, setError] = useState("");
  const [status, setStatus] = useState("");
  return { error, setError, status, setStatus };
}

type ConflictApi = {
  conflict: BodyConflict | null;
  clearConflict: () => void;
  enterConflict: () => Promise<void>;
  resolveDiscard: () => void;
  resolveMerge: () => void;
};

function useBodyConflictState(
  courseId: string,
  sectionId: string,
  state: BodyState,
  onRefresh: () => Promise<unknown>,
  notices: BodyNotices,
): ConflictApi {
  const [conflict, setConflict] = useState<BodyConflict | null>(null);
  const activeConflict = conflict ?? state.syncConflict;

  function clearConflict() {
    setConflict(null);
    state.setSyncConflict(null);
  }

  async function enterConflict() {
    const latest = await courseAuthoringApi.getDraftSectionBody(courseId, sectionId);
    setConflict({
      latestBodyMarkdown: latest.bodyMarkdown,
      latestReferences: latest.references,
      latestRevision: latest.draftRevision,
    });
    state.setSyncConflict(null);
    try {
      await onRefresh();
    } catch {
      // Keep the conflict visible even when the parent refresh fails.
    }
  }

  function resolveDiscard() {
    if (!activeConflict) return;
    state.setBodyMarkdown(activeConflict.latestBodyMarkdown);
    state.setReferences(activeConflict.latestReferences);
    state.setBaseBodyMarkdown(activeConflict.latestBodyMarkdown);
    state.setBaseReferences(activeConflict.latestReferences);
    state.setLoadedRevision(activeConflict.latestRevision);
    state.setPersistedIds(
      new Set(activeConflict.latestReferences.map((reference) => reference.referenceId)),
    );
    clearConflict();
    notices.setError("");
    notices.setStatus(`已放弃本地修改并加载最新正文（版本 ${activeConflict.latestRevision}）。`);
  }

  function resolveMerge() {
    if (!activeConflict) return;
    state.setBaseBodyMarkdown(activeConflict.latestBodyMarkdown);
    state.setBaseReferences(activeConflict.latestReferences);
    state.setLoadedRevision(activeConflict.latestRevision);
    clearConflict();
    notices.setError("");
    notices.setStatus(
      `已载入最新正文版本 ${activeConflict.latestRevision} 作为保存基线，请核对并合并后保存。`,
    );
  }

  return {
    conflict: activeConflict,
    clearConflict,
    enterConflict,
    resolveDiscard,
    resolveMerge,
  };
}

type SavedBody = {
  draftRevision: number;
  bodyMarkdown: string;
  references: SectionMaterialReference[];
};

function applySavedBody(
  state: BodyState,
  result: SavedBody,
  conflict: ConflictApi,
  onSaved: (revision: number) => void,
) {
  state.setBodyMarkdown(result.bodyMarkdown);
  state.setReferences(result.references);
  state.setBaseBodyMarkdown(result.bodyMarkdown);
  state.setBaseReferences(result.references);
  state.setLoadedRevision(result.draftRevision);
  state.setPersistedIds(new Set(result.references.map((reference) => reference.referenceId)));
  conflict.clearConflict();
  onSaved(result.draftRevision);
}

async function ensureSectionBinding(
  courseId: string,
  sectionId: string,
  material: PickerMaterialRow,
  state: BodyState,
  onSaved: (revision: number) => void,
): Promise<number | null> {
  const revision = state.loadedRevision;
  if (revision === null) return null;
  if (hasSectionBinding(state.localBindings, sectionId, material.materialId)) return revision;
  const bindings = [
    ...state.localBindings.map(toBindingInput),
    { targetType: "SECTION" as const, targetId: sectionId, materialId: material.materialId },
  ];
  const result = await courseAuthoringApi.saveDraftBindings(courseId, {
    draftRevision: revision,
    bindings,
  });
  state.setLoadedRevision(result.draftRevision);
  state.setLocalBindings([
    ...state.localBindings,
    {
      bindingId: `local-${material.materialId}`,
      targetType: "SECTION",
      targetId: sectionId,
      materialId: material.materialId,
      materialName: material.fileName,
      materialOpenable: true,
    },
  ]);
  onSaved(result.draftRevision);
  return result.draftRevision;
}

function insertNewReference(
  state: BodyState,
  material: PickerMaterialRow,
  insertNode?: (referenceId: string) => boolean,
) {
  const reference: SectionMaterialReference = {
    referenceId: crypto.randomUUID(),
    logicalFileId: material.logicalFileId,
    displayMode: defaultDisplayMode(material.mediaType),
  };
  state.rememberReference(reference);
  state.setReferences((current) => [...current, reference]);
  state.setMediaByRef((current) => ({
    ...current,
    [reference.referenceId]: { fileName: material.fileName, mediaType: material.mediaType },
  }));
  if (insertNode?.(reference.referenceId)) return;
  state.setBodyMarkdown((current) => appendMarker(current, reference.referenceId));
}

function useBodyEditing(
  { courseId, sectionId, onSaved, wysiwygSafety }: EditingInput,
  state: BodyState,
  conflictApi: ConflictApi,
  notices: BodyNotices,
) {
  const [busy, setBusy] = useState(false);
  const [pickerOpen, setPickerOpen] = useState(false);

  async function save() {
    const revision = state.loadedRevision;
    if (busy || conflictApi.conflict || revision === null) return;
    if (!wysiwygSafety.safe && wysiwygSafety.rejectsRawHtml) {
      notices.setError("保存已取消：请先按提示修正源码中的原始 HTML，未保存内容已保留。");
      notices.setStatus("");
      return;
    }
    setBusy(true);
    notices.setError("");
    notices.setStatus("");
    try {
      const result = await courseAuthoringApi.saveDraftSectionBody(courseId, sectionId, {
        draftRevision: revision,
        bodyMarkdown: state.bodyMarkdown,
        references: state.references,
      });
      applySavedBody(state, result, conflictApi, onSaved);
      notices.setStatus("小节正文已保存。");
    } catch (failure) {
      if (isDraftConflict(failure)) {
        await conflictApi.enterConflict();
      } else {
        notices.setError(courseErrorMessage(failure));
      }
    } finally {
      setBusy(false);
    }
  }

  async function addMaterial(
    material: PickerMaterialRow,
    insertNode?: (referenceId: string) => boolean,
  ) {
    if (busy || conflictApi.conflict || state.loadedRevision === null) return;
    setBusy(true);
    notices.setError("");
    notices.setStatus("");
    try {
      const revision = await ensureSectionBinding(courseId, sectionId, material, state, onSaved);
      if (revision === null) return;
      insertNewReference(state, material, insertNode);
      setPickerOpen(false);
      notices.setStatus("已绑定资料并插入引用，请保存小节正文。");
    } catch (failure) {
      setPickerOpen(false);
      if (isDraftConflict(failure)) {
        await conflictApi.enterConflict();
      } else {
        notices.setError(courseErrorMessage(failure, "资料绑定或插入失败，请稍后重试。"));
      }
    } finally {
      setBusy(false);
    }
  }

  function insertMarker(referenceId: string, insertNode?: (referenceId: string) => boolean) {
    if (insertNode?.(referenceId)) return;
    state.setBodyMarkdown((current) => appendMarker(current, referenceId));
  }

  function changeDisplayMode(
    referenceId: string,
    displayMode: SectionMaterialReference["displayMode"],
  ) {
    state.setReferences((current) => updateReferenceMode(current, referenceId, displayMode));
  }

  return { busy, pickerOpen, setPickerOpen, save, addMaterial, insertMarker, changeDisplayMode };
}

export type SectionBodyEditorModel = EditorActions;

export function useSectionBodyEditor(input: EditorInput): SectionBodyEditorModel {
  const state = useBodyState(input.courseId, input.sectionId, input.draft);
  const notices = useBodyNotices();
  const wysiwygSafety = useMemo(
    () => checkWysiwygMarkdown(state.bodyMarkdown, state.references),
    [state.bodyMarkdown, state.references],
  );
  const conflictApi = useBodyConflictState(
    input.courseId,
    input.sectionId,
    state,
    input.onRefresh,
    notices,
  );
  const editing = useBodyEditing({ ...input, wysiwygSafety }, state, conflictApi, notices);
  const [requestedMode, setRequestedMode] = useState<BodyEditorMode>("wysiwyg");
  const mode: BodyEditorMode =
    requestedMode === "wysiwyg" && !wysiwygSafety.safe ? "source" : requestedMode;
  const setMode = useCallback(
    (next: BodyEditorMode) => {
      if (next === "wysiwyg" && !wysiwygSafety.safe) {
        setRequestedMode("source");
        return;
      }
      setRequestedMode(next);
    },
    [wysiwygSafety.safe],
  );

  useEffect(() => {
    if (requestedMode === "wysiwyg" && !wysiwygSafety.safe) {
      setRequestedMode("source");
    }
  }, [requestedMode, wysiwygSafety.safe]);

  return {
    state,
    mode,
    setMode,
    busy: editing.busy,
    ...notices,
    conflict: conflictApi.conflict,
    pickerOpen: editing.pickerOpen,
    setPickerOpen: editing.setPickerOpen,
    save: editing.save,
    enterConflict: conflictApi.enterConflict,
    addMaterial: editing.addMaterial,
    resolveDiscard: conflictApi.resolveDiscard,
    resolveMerge: conflictApi.resolveMerge,
    insertMarker: editing.insertMarker,
    changeDisplayMode: editing.changeDisplayMode,
    wysiwygSafety,
  };
}
