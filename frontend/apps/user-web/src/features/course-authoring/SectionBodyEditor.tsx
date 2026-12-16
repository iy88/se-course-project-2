import { useRef, type RefObject } from "react";
import type { CourseDraftView, SectionMaterialReference } from "./api";
import { MaterialPicker } from "./MaterialPicker";
import { MaterialReferencePreview } from "./MaterialReferencePreview";
import { UnsavedChangesDialog, useUnsavedSectionGuard } from "./sectionNavigationGuard";
import {
  isSectionDirty,
  useSectionBodyEditor,
  type SectionBodyEditorModel,
} from "./sectionBodyEditorState";
import {
  ConflictPanel,
  SectionBodyAlerts,
  SectionBodyContent,
  SectionBodyHeader,
  SectionBodyLoadError,
  SectionBodyLoading,
  SectionReferencePanel,
} from "./SectionBodyEditorParts";
import { WysiwygEditor, type WysiwygEditorHandle } from "./WysiwygEditor";

function renderReferenceFor(
  editor: SectionBodyEditorModel,
  draft: CourseDraftView,
  sectionId: string,
) {
  const revision = editor.state.loadedRevision ?? draft.draftRevision;
  return (reference: SectionMaterialReference) => (
    <MaterialReferencePreview
      key={reference.referenceId}
      courseId={draft.courseId}
      sectionId={sectionId}
      contentId={draft.contentId}
      draftRevision={revision}
      reference={reference}
      persisted={editor.state.persistedIds.has(reference.referenceId)}
      fileName={editor.state.mediaByRef[reference.referenceId]?.fileName}
    />
  );
}

function SectionBodyEditorView({
  editor,
  courseId,
  sectionId,
  sectionTitle,
  draft,
  revision,
  locked,
  wysiwygRef,
  insertNodeInWysiwyg,
  handleWysiwygMarkdownChange,
}: {
  editor: SectionBodyEditorModel;
  courseId: string;
  sectionId: string;
  sectionTitle: string;
  draft: CourseDraftView;
  revision: number;
  locked: boolean;
  wysiwygRef: RefObject<WysiwygEditorHandle | null>;
  insertNodeInWysiwyg: (referenceId: string) => boolean;
  handleWysiwygMarkdownChange: (markdown: string, materialReferenceIds: string[]) => void;
}) {
  const blocker = useUnsavedSectionGuard(isSectionDirty(editor.state));
  return (
    <div className="section-editor">
      <SectionBodyHeader
        sectionTitle={sectionTitle}
        mode={editor.mode}
        busy={editor.busy}
        locked={locked}
        onModeChange={editor.setMode}
        onOpenPicker={() => editor.setPickerOpen(true)}
      />
      <SectionBodyModeContent
        editor={editor}
        courseId={courseId}
        sectionId={sectionId}
        draft={draft}
        revision={revision}
        locked={locked}
        wysiwygRef={wysiwygRef}
        handleWysiwygMarkdownChange={handleWysiwygMarkdownChange}
      />
      <SectionReferencePanel
        references={editor.state.references}
        mediaByRef={editor.state.mediaByRef}
        locked={locked}
        busy={editor.busy}
        onChangeDisplayMode={editor.changeDisplayMode}
        onInsertMarker={(referenceId) =>
          editor.insertMarker(
            referenceId,
            editor.mode === "wysiwyg" ? insertNodeInWysiwyg : undefined,
          )
        }
      />
      {editor.conflict ? (
        <ConflictPanel
          conflict={editor.conflict}
          busy={editor.busy}
          onDiscard={editor.resolveDiscard}
          onMerge={editor.resolveMerge}
        />
      ) : null}
      <SectionBodyAlerts error={editor.error} status={editor.status} />
      <div className="actions">
        <button
          type="button"
          className="button"
          disabled={editor.busy || locked || editor.state.loadedRevision === null}
          onClick={() => void editor.save()}
        >
          {editor.busy ? "正在保存…" : "保存小节正文"}
        </button>
      </div>
      {editor.pickerOpen ? (
        <MaterialPicker
          courseId={courseId}
          contentId={draft.contentId}
          draftRevision={revision}
          busy={editor.busy}
          onSelect={(material) =>
            void editor.addMaterial(
              material,
              editor.mode === "wysiwyg" ? insertNodeInWysiwyg : undefined,
            )
          }
          onClose={() => editor.setPickerOpen(false)}
        />
      ) : null}
      {blocker.status === "blocked" ? (
        <UnsavedChangesDialog onCancel={blocker.reset} onConfirm={blocker.proceed} />
      ) : null}
    </div>
  );
}

function SectionBodyModeContent({
  editor,
  courseId,
  sectionId,
  draft,
  revision,
  locked,
  wysiwygRef,
  handleWysiwygMarkdownChange,
}: {
  editor: SectionBodyEditorModel;
  courseId: string;
  sectionId: string;
  draft: CourseDraftView;
  revision: number;
  locked: boolean;
  wysiwygRef: RefObject<WysiwygEditorHandle | null>;
  handleWysiwygMarkdownChange: (markdown: string, materialReferenceIds: string[]) => void;
}) {
  return (
    <>
      {editor.wysiwygSafety.safe ? null : (
        <p id="wysiwyg-unavailable-reason" className="notice" role="status">
          {editor.wysiwygSafety.reason}
        </p>
      )}
      {editor.mode === "wysiwyg" ? (
        <WysiwygEditor
          ref={wysiwygRef}
          markdown={editor.state.bodyMarkdown}
          references={editor.state.references}
          courseId={courseId}
          sectionId={sectionId}
          contentId={draft.contentId}
          draftRevision={revision}
          persistedIds={editor.state.persistedIds}
          mediaByRef={editor.state.mediaByRef}
          disabled={editor.busy || locked}
          onMarkdownChange={handleWysiwygMarkdownChange}
        />
      ) : (
        <SectionBodyContent
          mode={editor.mode}
          bodyMarkdown={editor.state.bodyMarkdown}
          references={editor.state.references}
          busy={editor.busy}
          locked={locked}
          renderedReferences={renderReferenceFor(editor, draft, sectionId)}
          onBodyMarkdownChange={editor.state.setBodyMarkdown}
        />
      )}
    </>
  );
}

export function SectionBodyEditor({
  courseId,
  sectionId,
  sectionTitle,
  draft,
  onSaved,
  onRefresh,
}: {
  courseId: string;
  sectionId: string;
  sectionTitle: string;
  draft: CourseDraftView;
  onSaved: (revision: number) => void;
  onRefresh: () => Promise<unknown>;
}) {
  const editor = useSectionBodyEditor({ courseId, sectionId, draft, onSaved, onRefresh });
  const wysiwygRef = useRef<WysiwygEditorHandle | null>(null);

  if (editor.state.bodyQuery.isPending) return <SectionBodyLoading />;
  if (editor.state.bodyQuery.isError) {
    return (
      <SectionBodyLoadError
        error={editor.state.bodyQuery.error}
        onRetry={() => void editor.state.bodyQuery.refetch()}
        onReloadDirectory={() => {
          void onRefresh()
            .then(() => editor.state.bodyQuery.refetch())
            .catch(() => undefined);
        }}
      />
    );
  }
  if (editor.state.loadedRevision === null) return <SectionBodyLoading />;

  const locked = editor.conflict !== null;
  const revision = editor.state.loadedRevision;
  const insertNodeInWysiwyg = (referenceId: string) =>
    wysiwygRef.current?.insertMaterialNode(referenceId) ?? false;
  const handleWysiwygMarkdownChange = (markdown: string, materialReferenceIds: string[]) => {
    editor.state.setBodyMarkdown(markdown);
    editor.state.syncReferencesFromMaterialNodes(materialReferenceIds);
  };

  return (
    <SectionBodyEditorView
      editor={editor}
      courseId={courseId}
      sectionId={sectionId}
      sectionTitle={sectionTitle}
      draft={draft}
      revision={revision}
      locked={locked}
      wysiwygRef={wysiwygRef}
      insertNodeInWysiwyg={insertNodeInWysiwyg}
      handleWysiwygMarkdownChange={handleWysiwygMarkdownChange}
    />
  );
}
