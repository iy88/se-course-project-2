import type { ReactNode } from "react";
import type { CourseDraftView, SectionMaterialReference } from "./api";
import { MarkdownPreview } from "./MarkdownPreview";
import { MaterialPicker } from "./MaterialPicker";
import { MaterialReferencePreview } from "./MaterialReferencePreview";
import { courseErrorMessage, isSectionNotFound } from "./messages";
import { UnsavedChangesDialog, useUnsavedSectionGuard } from "./sectionNavigationGuard";
import {
  isSectionDirty,
  useSectionBodyEditor,
  type BodyConflict,
  type BodyEditorMode,
  type SectionBodyEditorModel,
} from "./sectionBodyEditorState";

const displayModeLabels: Record<SectionMaterialReference["displayMode"], string> = {
  IMAGE: "图片",
  PDF: "PDF",
  DOWNLOAD: "下载",
};

const displayModes: SectionMaterialReference["displayMode"][] = ["IMAGE", "PDF", "DOWNLOAD"];

function SectionBodyLoading() {
  return (
    <div className="status-card loading-card" role="status">
      <span className="spinner" aria-hidden="true" />
      <p>正在加载小节正文…</p>
    </div>
  );
}

function SectionBodyLoadError({
  error,
  onRetry,
  onReloadDirectory,
}: {
  error: unknown;
  onRetry: () => void;
  onReloadDirectory: () => void;
}) {
  return (
    <div className="notice notice-error" role="alert">
      {courseErrorMessage(error, "小节正文加载失败，请重试。")}
      <button type="button" className="link-button" onClick={onRetry}>
        重试
      </button>
      {isSectionNotFound(error) ? (
        <button type="button" className="link-button" onClick={onReloadDirectory}>
          刷新课程目录
        </button>
      ) : null}
    </div>
  );
}

function SectionBodyHeader({
  sectionTitle,
  mode,
  busy,
  locked,
  onModeChange,
  onOpenPicker,
}: {
  sectionTitle: string;
  mode: BodyEditorMode;
  busy: boolean;
  locked: boolean;
  onModeChange: (mode: BodyEditorMode) => void;
  onOpenPicker: () => void;
}) {
  return (
    <div className="panel-heading">
      <h3>{sectionTitle}</h3>
      <div className="actions">
        <button
          type="button"
          className="button button-secondary button-sm"
          onClick={onOpenPicker}
          disabled={busy || locked}
        >
          插入资料
        </button>
        <button
          type="button"
          className={mode === "source" ? "button button-sm" : "button button-secondary button-sm"}
          onClick={() => onModeChange("source")}
          aria-pressed={mode === "source"}
        >
          源码
        </button>
        <button
          type="button"
          className={mode === "preview" ? "button button-sm" : "button button-secondary button-sm"}
          onClick={() => onModeChange("preview")}
          aria-pressed={mode === "preview"}
        >
          预览
        </button>
      </div>
    </div>
  );
}

function SectionBodyContent({
  mode,
  bodyMarkdown,
  references,
  busy,
  locked,
  renderedReferences,
  onBodyMarkdownChange,
}: {
  mode: BodyEditorMode;
  bodyMarkdown: string;
  references: SectionMaterialReference[];
  busy: boolean;
  locked: boolean;
  renderedReferences: (reference: SectionMaterialReference) => ReactNode;
  onBodyMarkdownChange: (value: string) => void;
}) {
  if (mode === "source") {
    return (
      <div className="form">
        <label className="field">
          <span>Markdown 源码</span>
          <textarea
            rows={12}
            value={bodyMarkdown}
            onChange={(event) => onBodyMarkdownChange(event.target.value)}
            disabled={busy || locked}
            placeholder={'支持标题、列表、链接、代码块和 ::material{ref="..."} 资料标记。'}
          />
        </label>
      </div>
    );
  }
  return (
    <div className="markdown-frame" aria-label="正文预览">
      <MarkdownPreview
        markdown={bodyMarkdown}
        references={references}
        renderReference={renderedReferences}
      />
    </div>
  );
}

function SectionReferencePanel({
  references,
  mediaByRef,
  locked,
  busy,
  onChangeDisplayMode,
  onInsertMarker,
}: {
  references: SectionMaterialReference[];
  mediaByRef: Record<string, { fileName: string }>;
  locked: boolean;
  busy: boolean;
  onChangeDisplayMode: (
    referenceId: string,
    displayMode: SectionMaterialReference["displayMode"],
  ) => void;
  onInsertMarker: (referenceId: string) => void;
}) {
  return (
    <section className="reference-panel" aria-labelledby="section-references-heading">
      <h4 id="section-references-heading">资料引用</h4>
      {references.length === 0 ? (
        <p className="muted">本节还没有资料引用，可通过「插入资料」选择并绑定资料。</p>
      ) : (
        <ul className="reference-list">
          {references.map((reference) => (
            <li key={reference.referenceId} className="reference-row">
              <strong>
                {mediaByRef[reference.referenceId]?.fileName ?? reference.referenceId}
              </strong>
              <span className="muted">文件 {reference.logicalFileId.slice(0, 8)}</span>
              <label className="field field-inline">
                <span>展示方式</span>
                <select
                  aria-label={`引用 ${reference.referenceId} 展示方式`}
                  value={reference.displayMode}
                  onChange={(event) =>
                    onChangeDisplayMode(
                      reference.referenceId,
                      event.target.value as SectionMaterialReference["displayMode"],
                    )
                  }
                  disabled={busy || locked}
                >
                  {displayModes.map((value) => (
                    <option key={value} value={value}>
                      {displayModeLabels[value]}
                    </option>
                  ))}
                </select>
              </label>
              <button
                type="button"
                className="button button-secondary button-sm"
                onClick={() => onInsertMarker(reference.referenceId)}
                disabled={busy || locked}
              >
                插入标记
              </button>
            </li>
          ))}
        </ul>
      )}
    </section>
  );
}

function ConflictPanel({
  conflict,
  busy,
  onDiscard,
  onMerge,
}: {
  conflict: BodyConflict;
  busy: boolean;
  onDiscard: () => void;
  onMerge: () => void;
}) {
  return (
    <section className="notice notice-error conflict-panel" role="alert">
      <strong>草稿已被其他编辑更新，保存已暂停。</strong>
      <p>
        以下是服务器最新正文（草稿版本 {conflict.latestRevision}
        ）。请先核对，再选择放弃本地内容或明确合并。
      </p>
      <div className="markdown-frame" aria-label="服务器最新正文">
        <MarkdownPreview
          markdown={conflict.latestBodyMarkdown}
          references={conflict.latestReferences}
        />
      </div>
      <div className="actions">
        <button type="button" className="button button-secondary" disabled={busy} onClick={onMerge}>
          保留我的内容并基于最新版本合并
        </button>
        <button type="button" className="button" disabled={busy} onClick={onDiscard}>
          放弃本地修改并加载最新正文
        </button>
      </div>
    </section>
  );
}

function SectionBodyAlerts({ error, status }: { error: string; status: string }) {
  return (
    <>
      {error ? (
        <p className="notice notice-error" role="alert">
          {error}
        </p>
      ) : null}
      {status ? (
        <p className="notice" role="status">
          {status}
        </p>
      ) : null}
    </>
  );
}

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
  const dirty = isSectionDirty(editor.state);
  const blocker = useUnsavedSectionGuard(dirty);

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

  const locked = editor.conflict !== null;
  const revision = editor.state.loadedRevision ?? draft.draftRevision;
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
      <SectionBodyContent
        mode={editor.mode}
        bodyMarkdown={editor.state.bodyMarkdown}
        references={editor.state.references}
        busy={editor.busy}
        locked={locked}
        renderedReferences={renderReferenceFor(editor, draft, sectionId)}
        onBodyMarkdownChange={editor.state.setBodyMarkdown}
      />
      <SectionReferencePanel
        references={editor.state.references}
        mediaByRef={editor.state.mediaByRef}
        locked={locked}
        busy={editor.busy}
        onChangeDisplayMode={editor.changeDisplayMode}
        onInsertMarker={editor.insertMarker}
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
          onSelect={(material) => void editor.addMaterial(material)}
          onClose={() => editor.setPickerOpen(false)}
        />
      ) : null}
      {blocker.status === "blocked" ? (
        <UnsavedChangesDialog onCancel={blocker.reset} onConfirm={blocker.proceed} />
      ) : null}
    </div>
  );
}
