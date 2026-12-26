import { EditorIcon } from "./EditorIcon";
import { FormulaInput } from "./FormulaInput";
import { formulaMarkdown } from "./FormulaNode";
import { useRef, type ReactNode } from "react";
import type { SectionMaterialReference } from "./api";
import { MarkdownPreview } from "./MarkdownPreview";
import { courseErrorMessage, isSectionNotFound } from "./messages";
import type { BodyConflict, BodyEditorMode } from "./sectionBodyEditorState";

const displayModeLabels: Record<SectionMaterialReference["displayMode"], string> = {
  IMAGE: "图片",
  PDF: "PDF",
  DOWNLOAD: "下载",
};

const displayModes: SectionMaterialReference["displayMode"][] = ["IMAGE", "PDF", "DOWNLOAD"];

export function SectionBodyLoading() {
  return (
    <div className="status-card loading-card" role="status">
      <span className="spinner" aria-hidden="true" />
      <p>正在加载小节正文…</p>
    </div>
  );
}

export function SectionBodyLoadError({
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

export function SectionBodyHeader({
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
      <div className="editor-modes" role="group" aria-label="编辑与预览">
        <button
          type="button"
          className="editor-icon-button"
          title="插入资料"
          aria-label="插入资料"
          onClick={onOpenPicker}
          disabled={busy || locked}
        >
          <EditorIcon name="插入资料" />
        </button>
        {(
          [
            ["wysiwyg", "所见即所得"],
            ["source", "源码"],
            ["preview", "预览"],
          ] as const
        ).map(([value, label]) => (
          <button
            type="button"
            key={value}
            className="editor-icon-button"
            aria-label={label}
            title={label}
            onClick={() => onModeChange(value)}
            aria-pressed={mode === value}
          >
            <EditorIcon name={label} />
          </button>
        ))}
      </div>
    </div>
  );
}

export function SectionBodyContent({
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
  const source = useRef<HTMLTextAreaElement>(null);
  if (mode === "source") {
    return (
      <div className="form">
        <FormulaInput
          disabled={busy || locked}
          onInsert={(expression, display) => {
            const node = source.current;
            if (!node) return;
            const value = formulaMarkdown(expression, display);
            node.setRangeText(
              display ? "\n\n" + value + "\n\n" : value,
              node.selectionStart,
              node.selectionEnd,
              "end",
            );
            onBodyMarkdownChange(node.value);
            requestAnimationFrame(() => node.focus());
          }}
        />
        <label className="field">
          <span>Markdown 源码</span>
          <textarea
            ref={source}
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

export function SectionReferencePanel({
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

export function ConflictPanel({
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

export function SectionBodyAlerts({ error, status }: { error: string; status: string }) {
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
