import { materialSettings } from "../../../../../material-settings";
import { useEffect, useRef, useState, type KeyboardEvent as ReactKeyboardEvent } from "react";
import { useQuery } from "@tanstack/react-query";
import { ApiError, type ConfirmedDraftMaterial } from "@project2/api-client";
import type { CourseMaterialPickerProps } from "@project2/api-client";
import type { PickerMaterialPage } from "@project2/api-client/material";
import { api } from "../../api";
import { formatFileSize, type UploadStage } from "./material-upload";
import { useMaterialUpload } from "./use-material-upload";
import "./material-picker.css";

const stageLabels: Record<UploadStage, string> = {
  queued: "等待上传",
  hashing: "正在计算 SHA-256",
  uploading: "正在上传到存储",
  confirming: "正在确认上传",
  ready: "已确认并插入",
  failed: "上传未完成",
};

type PickerTab = "existing" | "upload";

const pickerTabs: { key: PickerTab; label: string }[] = [
  { key: "existing", label: "选择已有资料" },
  { key: "upload", label: "上传新资料" },
];

function describeError(error: unknown): string {
  if (error instanceof ApiError) return error.message;
  if (error instanceof Error && error.message !== "") return error.message;
  return "操作未完成，请重试。";
}

function mediaTypeLabel(mediaType: string): string {
  switch (mediaType) {
    case "application/pdf":
      return "PDF";
    case "application/vnd.openxmlformats-officedocument.wordprocessingml.document":
      return "Word 文档";
    case "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet":
      return "Excel 表格";
    case "application/vnd.openxmlformats-officedocument.presentationml.presentation":
      return "PPT 演示文稿";
    case "image/png":
      return "PNG 图片";
    case "image/jpeg":
      return "JPEG 图片";
    default:
      return "文件";
  }
}

function ExistingMaterialList({
  page,
  onInsert,
  onPage,
}: {
  page: PickerMaterialPage;
  onInsert: (file: ConfirmedDraftMaterial) => void;
  onPage: (next: number) => void;
}) {
  return (
    <>
      <ul className="material-picker-list" aria-label="可绑定资料">
        {page.items.map((row) => (
          <li key={row.logicalFileId} className="material-picker-row">
            <div className="material-picker-info">
              <span className="material-picker-name">{row.fileName}</span>
              <span className="material-picker-meta">{mediaTypeLabel(row.mediaType)}</span>
            </div>
            <div className="material-picker-action">
              <button
                type="button"
                className="button button-secondary button-sm"
                onClick={() =>
                  onInsert({
                    materialId: row.materialId,
                    logicalFileId: row.logicalFileId,
                    fileName: row.fileName,
                    mediaType: row.mediaType,
                  })
                }
              >
                插入
              </button>
            </div>
          </li>
        ))}
      </ul>
      {page.total > page.size ? (
        <div className="material-picker-pages">
          <button
            type="button"
            className="button button-secondary button-sm"
            disabled={page.page <= 1}
            onClick={() => onPage(page.page - 1)}
          >
            上一页
          </button>
          <span>第 {page.page} 页</span>
          <button
            type="button"
            className="button button-secondary button-sm"
            disabled={page.page * page.size >= page.total}
            onClick={() => onPage(page.page + 1)}
          >
            下一页
          </button>
        </div>
      ) : null}
    </>
  );
}

function ExistingMaterials({
  courseId,
  contentId,
  draftRevision,
  onInsert,
}: Pick<CourseMaterialPickerProps, "courseId" | "contentId" | "draftRevision" | "onInsert">) {
  const [keywordDraft, setKeywordDraft] = useState("");
  const [keyword, setKeyword] = useState("");
  const [page, setPage] = useState(1);
  const size = materialSettings.pageSize;
  const query = useQuery({
    queryKey: ["material-options", courseId, contentId, draftRevision, keyword, page],
    queryFn: () =>
      api.materials.listBindableDraftMaterials(
        courseId,
        contentId,
        draftRevision,
        keyword,
        page,
        size,
      ),
    placeholderData: (previous) => previous,
    retry: false,
  });
  return (
    <div className="material-picker-tab">
      <form
        className="material-picker-search"
        onSubmit={(event) => {
          event.preventDefault();
          setPage(1);
          setKeyword(keywordDraft.trim());
        }}
      >
        <label className="field">
          <span>资料名称</span>
          <input value={keywordDraft} onChange={(event) => setKeywordDraft(event.target.value)} />
        </label>
        <button type="submit" className="button button-secondary">
          查询
        </button>
      </form>
      {query.isPending ? <p className="material-picker-hint">正在加载可绑定的资料…</p> : null}
      {query.isError ? (
        <p className="material-picker-error" role="alert">
          {describeError(query.error)}
        </p>
      ) : null}
      {query.data && query.data.items.length === 0 ? (
        <p className="material-picker-hint">没有可绑定的资料，请先上传或调整查询条件。</p>
      ) : null}
      {query.data && query.data.items.length > 0 ? (
        <ExistingMaterialList page={query.data} onInsert={onInsert} onPage={setPage} />
      ) : null}
    </div>
  );
}

function UploadMaterials({
  onInsert,
  onDismiss,
}: {
  onInsert: (file: ConfirmedDraftMaterial) => void;
  onDismiss: () => void;
}) {
  const { items, start, retry } = useMaterialUpload(onInsert);
  const inputRef = useRef<HTMLInputElement>(null);
  const [problem, setProblem] = useState<string | undefined>(undefined);

  function begin() {
    const files = inputRef.current?.files ? Array.from(inputRef.current.files) : [];
    if (files.length === 0) {
      setProblem("请选择要上传的文件。");
      return;
    }
    setProblem(undefined);
    if (inputRef.current) inputRef.current.value = "";
    void start(files);
  }

  return (
    <div className="material-picker-tab">
      <p className="material-picker-hint">每个文件单独上传，确认后立即插入；失败项可单独重试。</p>
      <div className="field">
        <span>文件（可多选）</span>
        <div className="material-picker-file">
          <button
            type="button"
            className="button button-secondary"
            onClick={() => inputRef.current?.click()}
          >
            选择文件
          </button>
          <span className="material-picker-hint">可一次选择多个文件</span>
          <input
            ref={inputRef}
            type="file"
            className="visually-hidden"
            multiple
            onChange={() => setProblem(undefined)}
          />
        </div>
      </div>
      {problem ? (
        <p className="material-picker-error" role="alert">
          {problem}
        </p>
      ) : null}
      <div className="material-picker-actions">
        <button type="button" className="button button-primary" onClick={begin}>
          上传并插入
        </button>
        <button type="button" className="button button-secondary" onClick={onDismiss}>
          完成
        </button>
      </div>
      {items.length > 0 ? (
        <ul className="material-picker-list" aria-label="待上传文件">
          {items.map((item) => {
            const busy = ["queued", "hashing", "uploading", "confirming"].includes(item.stage);
            return (
              <li key={item.id} className="material-picker-row">
                <div className="material-picker-info">
                  <span className="material-picker-name">{item.file.name}</span>
                  <span className="material-picker-meta" role="status">
                    {formatFileSize(item.file.size)} · {stageLabels[item.stage]}
                    {busy && item.progress > 0 ? `（${item.progress}%）` : ""}
                    {item.stage === "failed" && item.error ? `：${item.error}` : ""}
                  </span>
                </div>
                {item.stage === "failed" ? (
                  <div className="material-picker-action">
                    <button
                      type="button"
                      className="button button-secondary button-sm"
                      disabled={busy}
                      onClick={() => retry(item.id)}
                    >
                      重试此项
                    </button>
                  </div>
                ) : null}
              </li>
            );
          })}
        </ul>
      ) : null}
    </div>
  );
}

function nextPickerTab(current: PickerTab, key: string): PickerTab | undefined {
  const index = pickerTabs.findIndex((item) => item.key === current);
  if (key === "ArrowRight") return pickerTabs[(index + 1) % pickerTabs.length]?.key;
  if (key === "ArrowLeft")
    return pickerTabs[(index - 1 + pickerTabs.length) % pickerTabs.length]?.key;
  if (key === "Home") return pickerTabs[0]?.key;
  if (key === "End") return pickerTabs[pickerTabs.length - 1]?.key;
  return undefined;
}

function PickerTabs({ tab, onSelect }: { tab: PickerTab; onSelect: (next: PickerTab) => void }) {
  const refs = useRef<Record<PickerTab, HTMLButtonElement | null>>({
    existing: null,
    upload: null,
  });
  function moveTab(event: ReactKeyboardEvent<HTMLButtonElement>, current: PickerTab) {
    const next = nextPickerTab(current, event.key);
    if (next === undefined) return;
    event.preventDefault();
    onSelect(next);
    refs.current[next]?.focus();
  }
  return (
    <div className="material-picker-tabs" role="tablist" aria-label="资料来源">
      {pickerTabs.map((item) => (
        <button
          key={item.key}
          id={`material-picker-tab-${item.key}`}
          ref={(node) => {
            refs.current[item.key] = node;
          }}
          type="button"
          role="tab"
          aria-selected={tab === item.key}
          aria-controls={`material-picker-panel-${item.key}`}
          tabIndex={tab === item.key ? 0 : -1}
          className="material-picker-tab-button"
          onClick={() => onSelect(item.key)}
          onKeyDown={(event) => moveTab(event, item.key)}
        >
          {item.label}
        </button>
      ))}
    </div>
  );
}

/**
 * Shared material picker for the course editor. Selecting an existing confirmed logical file or a
 * freshly confirmed upload returns the stable binding identity to the host, which owns the cursor
 * and the reference insertion.
 */
export function MaterialPicker({
  courseId,
  contentId,
  draftRevision,
  onInsert,
  onDismiss,
}: CourseMaterialPickerProps) {
  const [tab, setTab] = useState<PickerTab>("existing");
  useEffect(() => {
    const onKey = (event: KeyboardEvent) => {
      if (event.key === "Escape") onDismiss();
    };
    window.addEventListener("keydown", onKey);
    return () => window.removeEventListener("keydown", onKey);
  }, [onDismiss]);

  return (
    <div className="material-picker-backdrop" role="presentation">
      <div
        className="material-picker-dialog"
        role="dialog"
        aria-modal="true"
        aria-labelledby="material-picker-title"
      >
        <div className="material-picker-head">
          <h2 id="material-picker-title">插入资料</h2>
          <button type="button" className="button button-secondary button-sm" onClick={onDismiss}>
            关闭
          </button>
        </div>
        <PickerTabs tab={tab} onSelect={setTab} />
        <div
          id="material-picker-panel-existing"
          className="material-picker-panel"
          role="tabpanel"
          aria-labelledby="material-picker-tab-existing"
          hidden={tab !== "existing"}
        >
          {tab === "existing" ? (
            <ExistingMaterials
              courseId={courseId}
              contentId={contentId}
              draftRevision={draftRevision}
              onInsert={(file) => {
                onInsert(file);
                onDismiss();
              }}
            />
          ) : null}
        </div>
        <div
          id="material-picker-panel-upload"
          className="material-picker-panel"
          role="tabpanel"
          aria-labelledby="material-picker-tab-upload"
          hidden={tab !== "upload"}
        >
          {tab === "upload" ? <UploadMaterials onInsert={onInsert} onDismiss={onDismiss} /> : null}
        </div>
      </div>
    </div>
  );
}
