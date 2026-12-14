import { useQuery } from "@tanstack/react-query";
import { useEffect, useState } from "react";
import { courseAuthoringApi, type SectionMaterialReference } from "./api";
import { MarkdownPreview } from "./MarkdownPreview";
import { courseErrorMessage, isDraftConflict } from "./messages";

const displayModeLabels: Record<SectionMaterialReference["displayMode"], string> = {
  IMAGE: "图片",
  PDF: "PDF",
  DOWNLOAD: "下载",
};

const displayModes: SectionMaterialReference["displayMode"][] = ["IMAGE", "PDF", "DOWNLOAD"];

function appendMarker(current: string, referenceId: string): string {
  const prefix = current === "" || current.endsWith("\n") ? current : `${current}\n`;
  return `${prefix}::material{ref="${referenceId}"}\n`;
}

function updateReferenceMode(
  current: SectionMaterialReference[],
  referenceId: string,
  displayMode: SectionMaterialReference["displayMode"],
): SectionMaterialReference[] {
  return current.map((reference) =>
    reference.referenceId === referenceId ? { ...reference, displayMode } : reference,
  );
}

function SectionBodyLoading() {
  return (
    <div className="status-card loading-card" role="status">
      <span className="spinner" aria-hidden="true" />
      <p>正在加载小节正文…</p>
    </div>
  );
}

function SectionBodyLoadError({ error, onRetry }: { error: unknown; onRetry: () => void }) {
  return (
    <div className="notice notice-error" role="alert">
      {courseErrorMessage(error, "小节正文加载失败，请重试。")}
      <button type="button" className="link-button" onClick={onRetry}>
        重试
      </button>
    </div>
  );
}

function SectionBodyHeader({
  sectionTitle,
  mode,
  onModeChange,
}: {
  sectionTitle: string;
  mode: "source" | "preview";
  onModeChange: (mode: "source" | "preview") => void;
}) {
  return (
    <div className="panel-heading">
      <h3>{sectionTitle}</h3>
      <div className="actions">
        <button
          type="button"
          className={mode === "source" ? "button button-sm" : "button button-secondary button-sm"}
          onClick={() => onModeChange("source")}
        >
          源码
        </button>
        <button
          type="button"
          className={mode === "preview" ? "button button-sm" : "button button-secondary button-sm"}
          onClick={() => onModeChange("preview")}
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
  onBodyMarkdownChange,
}: {
  mode: "source" | "preview";
  bodyMarkdown: string;
  references: SectionMaterialReference[];
  busy: boolean;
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
            disabled={busy}
            placeholder={'支持标题、列表、链接、代码块和 ::material{ref="..."} 资料标记。'}
          />
        </label>
      </div>
    );
  }
  return (
    <div className="markdown-frame" aria-label="正文预览">
      <MarkdownPreview markdown={bodyMarkdown} references={references} />
    </div>
  );
}

function SectionReferencePanel({
  references,
  busy,
  onChangeDisplayMode,
  onInsertMarker,
}: {
  references: SectionMaterialReference[];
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
        <p className="muted">本节还没有资料引用。</p>
      ) : (
        <ul className="reference-list">
          {references.map((reference) => (
            <li key={reference.referenceId} className="reference-row">
              <code>{reference.referenceId}</code>
              <span className="muted">文件 {reference.logicalFileId}</span>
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
                  disabled={busy}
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
                disabled={busy}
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

function SectionBodyAlerts({
  error,
  conflict,
  status,
  onReloadLatest,
}: {
  error: string;
  conflict: boolean;
  status: string;
  onReloadLatest: () => void;
}) {
  return (
    <>
      {error ? (
        <p className="notice notice-error" role="alert">
          {error}
        </p>
      ) : null}
      {conflict ? (
        <div className="notice notice-error" role="alert">
          <span>草稿已被其他编辑更新，你的未保存正文仍保留，请核对后再次保存。</span>
          <button type="button" className="link-button" onClick={onReloadLatest}>
            放弃本地修改并加载最新正文
          </button>
        </div>
      ) : null}
      {status ? (
        <p className="notice" role="status">
          {status}
        </p>
      ) : null}
    </>
  );
}

function useSectionBodyEditor({
  courseId,
  sectionId,
  revision,
  onSaved,
  onRefresh,
}: {
  courseId: string;
  sectionId: string;
  revision: number;
  onSaved: (revision: number) => void;
  onRefresh: () => Promise<unknown>;
}) {
  const bodyQuery = useQuery({
    queryKey: ["protected", "course-authoring", "section-body", courseId, sectionId],
    queryFn: () => courseAuthoringApi.getDraftSectionBody(courseId, sectionId),
    retry: false,
    staleTime: 0,
  });
  const [bodyMarkdown, setBodyMarkdown] = useState("");
  const [references, setReferences] = useState<SectionMaterialReference[]>([]);
  const [initialized, setInitialized] = useState(false);
  const [mode, setMode] = useState<"source" | "preview">("source");
  const [busy, setBusy] = useState(false);
  const [error, setError] = useState("");
  const [conflict, setConflict] = useState(false);
  const [status, setStatus] = useState("");

  useEffect(() => {
    const data = bodyQuery.data;
    if (data && !initialized) {
      setBodyMarkdown(data.bodyMarkdown);
      setReferences(data.references);
      setInitialized(true);
    }
  }, [bodyQuery.data, initialized]);

  function insertMarker(referenceId: string) {
    setBodyMarkdown((current) => appendMarker(current, referenceId));
  }

  function changeDisplayMode(
    referenceId: string,
    displayMode: SectionMaterialReference["displayMode"],
  ) {
    setReferences((current) => updateReferenceMode(current, referenceId, displayMode));
  }

  async function save() {
    if (busy) return;
    setBusy(true);
    setError("");
    setStatus("");
    setConflict(false);
    try {
      const result = await courseAuthoringApi.saveDraftSectionBody(courseId, sectionId, {
        draftRevision: revision,
        bodyMarkdown,
        references,
      });
      setBodyMarkdown(result.bodyMarkdown);
      setReferences(result.references);
      setInitialized(true);
      onSaved(result.draftRevision);
      setStatus("小节正文已保存。");
    } catch (failure) {
      if (isDraftConflict(failure)) {
        setConflict(true);
        await Promise.all([onRefresh(), bodyQuery.refetch()]);
      } else {
        setError(courseErrorMessage(failure));
      }
    } finally {
      setBusy(false);
    }
  }

  function reloadLatest() {
    const latest = bodyQuery.data;
    if (latest) {
      setBodyMarkdown(latest.bodyMarkdown);
      setReferences(latest.references);
    }
    setConflict(false);
    setError("");
  }

  return {
    bodyQuery,
    bodyMarkdown,
    setBodyMarkdown,
    references,
    mode,
    setMode,
    busy,
    error,
    conflict,
    status,
    insertMarker,
    changeDisplayMode,
    save,
    reloadLatest,
  };
}

export function SectionBodyEditor({
  courseId,
  sectionId,
  sectionTitle,
  revision,
  onSaved,
  onRefresh,
}: {
  courseId: string;
  sectionId: string;
  sectionTitle: string;
  revision: number;
  onSaved: (revision: number) => void;
  onRefresh: () => Promise<unknown>;
}) {
  const editor = useSectionBodyEditor({ courseId, sectionId, revision, onSaved, onRefresh });

  if (editor.bodyQuery.isPending) return <SectionBodyLoading />;
  if (editor.bodyQuery.isError) {
    return (
      <SectionBodyLoadError
        error={editor.bodyQuery.error}
        onRetry={() => void editor.bodyQuery.refetch()}
      />
    );
  }

  return (
    <div className="section-editor">
      <SectionBodyHeader
        sectionTitle={sectionTitle}
        mode={editor.mode}
        onModeChange={editor.setMode}
      />
      <SectionBodyContent
        mode={editor.mode}
        bodyMarkdown={editor.bodyMarkdown}
        references={editor.references}
        busy={editor.busy}
        onBodyMarkdownChange={editor.setBodyMarkdown}
      />
      <SectionReferencePanel
        references={editor.references}
        busy={editor.busy}
        onChangeDisplayMode={editor.changeDisplayMode}
        onInsertMarker={editor.insertMarker}
      />
      <SectionBodyAlerts
        error={editor.error}
        conflict={editor.conflict}
        status={editor.status}
        onReloadLatest={editor.reloadLatest}
      />
      <div className="actions">
        <button
          type="button"
          className="button"
          disabled={editor.busy}
          onClick={() => void editor.save()}
        >
          {editor.busy ? "正在保存…" : "保存小节正文"}
        </button>
      </div>
    </div>
  );
}
