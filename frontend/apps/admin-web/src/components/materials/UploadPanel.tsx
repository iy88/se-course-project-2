import { useRef, useState, type RefObject } from "react";
import type { MaterialWorkbenchRow } from "@project2/api-client/material";
import { formatFileSize } from "../../material-labels";
import type { MaterialSearch } from "../../material-search";
import type { PanelUploadItem, PanelUploadStage, UploadMode } from "./material-upload-flow";
import { useUploadPanel } from "./use-upload-panel";

const stageLabels: Record<PanelUploadStage, string> = {
  queued: "等待上传",
  hashing: "正在计算 SHA-256",
  issuing: "正在申请上传票据",
  uploading: "正在上传到存储",
  confirming: "正在确认上传",
  ready: "已确认，可送审",
  submitting: "正在送审",
  submitted: "已送审",
  failed: "上传未完成",
};

function ItemRow({
  item,
  onRetry,
  onSubmit,
}: {
  item: PanelUploadItem;
  onRetry: () => void;
  onSubmit: () => void;
}) {
  const busy = ["hashing", "issuing", "uploading", "confirming", "submitting"].includes(item.stage);
  const progress =
    (item.stage === "hashing" || item.stage === "uploading") && item.progress > 0
      ? `（${item.progress}%）`
      : "";
  return (
    <li className="material-upload-item" data-stage={item.stage}>
      <div className="material-upload-main">
        <span className="material-upload-name">{item.file.name}</span>
        <span className="muted material-upload-size">{formatFileSize(item.file.size)}</span>
      </div>
      <div className="material-upload-state">
        <span role="status">
          {stageLabels[item.stage]}
          {progress}
        </span>
        {item.stage === "failed" && item.error ? (
          <span className="material-upload-error" role="alert">
            {item.error}
          </span>
        ) : null}
      </div>
      <div className="material-upload-actions">
        {item.stage === "failed" ? (
          <button type="button" className="button" disabled={busy} onClick={onRetry}>
            重试此项
          </button>
        ) : null}
        {item.stage === "ready" ? (
          <button
            type="button"
            className="button button-primary"
            disabled={busy}
            onClick={onSubmit}
          >
            送审
          </button>
        ) : null}
      </div>
    </li>
  );
}

function FilePicker({
  mode,
  fileInput,
  running,
  selectedCount,
  onFiles,
}: {
  mode: UploadMode;
  fileInput: RefObject<HTMLInputElement | null>;
  running: boolean;
  selectedCount: number;
  onFiles: (files: File[]) => void;
}) {
  return (
    <div className="field">
      <span>{mode === "new" ? "文件（可多选）" : "文件（一次一个）"}</span>
      <div className="file-picker">
        <button
          type="button"
          className="button"
          disabled={running}
          onClick={() => fileInput.current?.click()}
        >
          选择文件
        </button>
        <span className="muted file-picker-hint">
          {selectedCount > 0
            ? `已选择 ${selectedCount} 个文件`
            : mode === "new"
              ? "可一次选择多个文件，上传成功后可分别送审"
              : "一次选择一个文件"}
        </span>
        <input
          ref={fileInput}
          type="file"
          className="visually-hidden"
          multiple={mode === "new"}
          disabled={running}
          onChange={(event) => {
            const files = Array.from(event.currentTarget.files ?? []);
            event.currentTarget.value = "";
            onFiles(files);
          }}
        />
      </div>
    </div>
  );
}

function UploadFields({
  mode,
  onMode,
  baseName,
  onBaseName,
  versionNote,
  onVersionNote,
  rows,
  materialId,
  onNavigate,
  fileInput,
  running,
  selectedCount,
  onFiles,
}: {
  mode: UploadMode;
  onMode: (mode: UploadMode) => void;
  baseName: string;
  onBaseName: (value: string) => void;
  versionNote: string;
  onVersionNote: (value: string) => void;
  rows: MaterialWorkbenchRow[];
  materialId?: string;
  onNavigate: (next: Partial<MaterialSearch>) => void;
  fileInput: RefObject<HTMLInputElement | null>;
  running: boolean;
  selectedCount: number;
  onFiles: (files: File[]) => void;
}) {
  return (
    <>
      <div className="actions">
        <label className="material-checkbox">
          <input
            type="radio"
            name="materialMode"
            checked={mode === "new"}
            disabled={running}
            onChange={() => onMode("new")}
          />
          <span>新建资料</span>
        </label>
        <label className="material-checkbox">
          <input
            type="radio"
            name="materialMode"
            checked={mode === "version"}
            disabled={running}
            onChange={() => onMode("version")}
          />
          <span>为已有资料上传新版本</span>
        </label>
      </div>
      {mode === "new" ? (
        <label className="field">
          <span>资料名称（多文件时附加文件名）</span>
          <input
            value={baseName}
            disabled={running}
            onChange={(event) => onBaseName(event.target.value)}
          />
        </label>
      ) : (
        <label className="field">
          <span>资料</span>
          <select
            value={materialId ?? ""}
            disabled={running}
            onChange={(event) => onNavigate({ material: event.target.value || undefined })}
          >
            <option value="">请选择资料</option>
            {rows.map((row) => (
              <option key={row.materialId} value={row.materialId}>
                {row.name}
              </option>
            ))}
          </select>
        </label>
      )}
      <label className="field">
        <span>版本说明</span>
        <input
          value={versionNote}
          disabled={running}
          onChange={(event) => onVersionNote(event.target.value)}
        />
      </label>
      <FilePicker
        mode={mode}
        fileInput={fileInput}
        running={running}
        selectedCount={selectedCount}
        onFiles={onFiles}
      />
    </>
  );
}

function UploadQueue({
  items,
  onRetry,
  onSubmit,
}: {
  items: PanelUploadItem[];
  onRetry: (item: PanelUploadItem) => void;
  onSubmit: (item: PanelUploadItem) => void;
}) {
  if (items.length === 0) return null;
  return (
    <ul className="material-upload-list">
      {items.map((item) => (
        <ItemRow
          key={item.id}
          item={item}
          onRetry={() => onRetry(item)}
          onSubmit={() => onSubmit(item)}
        />
      ))}
    </ul>
  );
}

export function UploadPanel({
  rows,
  materialId,
  onNavigate,
}: {
  rows: MaterialWorkbenchRow[];
  materialId?: string;
  onNavigate: (next: Partial<MaterialSearch>) => void;
}) {
  const queue = useUploadPanel();
  const [mode, setMode] = useState<UploadMode>(materialId ? "version" : "new");
  const [baseName, setBaseName] = useState("");
  const [versionNote, setVersionNote] = useState("");
  const [problem, setProblem] = useState<string | undefined>(undefined);
  const fileInput = useRef<HTMLInputElement>(null);
  const hasQueued = queue.items.some((item) => item.stage === "queued");

  function changeMode(next: UploadMode) {
    if (next === mode || queue.running) return;
    setMode(next);
    const hadSelection = queue.items.length > 0;
    queue.clear();
    setProblem(hadSelection ? "已切换上传模式，请重新选择文件。" : undefined);
  }

  function chooseFiles(files: File[]) {
    if (files.length === 0) {
      setProblem("请选择要上传的文件。");
      return;
    }
    if (mode === "version" && files.length > 1) {
      setProblem("为已有资料上传新版本时一次只能选择一个文件。");
      return;
    }
    setProblem(undefined);
    queue.select(files);
  }

  function start() {
    if (versionNote.trim() === "") {
      setProblem("请填写版本说明。");
      return;
    }
    if (mode === "version" && queue.items.length > 1) {
      setProblem("为已有资料上传新版本时一次只能选择一个文件，请重新选择。");
      return;
    }
    if (!hasQueued) {
      setProblem("请选择要上传的文件。");
      return;
    }
    setProblem(undefined);
    void queue.start({ mode, materialId, versionNote }, baseName);
  }

  return (
    <section className="panel" aria-labelledby="material-upload-title">
      <div className="panel-heading">
        <h3 id="material-upload-title">上传与版本</h3>
      </div>
      <p className="panel-hint">上传成功的文件可单独送审；失败项可单独重试，成功项不会重复上传。</p>
      <UploadFields
        mode={mode}
        onMode={changeMode}
        baseName={baseName}
        onBaseName={setBaseName}
        versionNote={versionNote}
        onVersionNote={setVersionNote}
        rows={rows}
        materialId={materialId}
        onNavigate={onNavigate}
        fileInput={fileInput}
        running={queue.running}
        selectedCount={queue.items.length}
        onFiles={chooseFiles}
      />
      {problem ? (
        <p className="notice notice-error" role="alert">
          {problem}
        </p>
      ) : null}
      <div className="actions">
        <button
          type="button"
          className="button button-primary"
          disabled={queue.running || (queue.items.length > 0 && !hasQueued)}
          onClick={start}
        >
          {queue.running ? "正在处理…" : "开始上传"}
        </button>
      </div>
      <UploadQueue
        items={queue.items}
        onRetry={(item) => void queue.retry(item.id)}
        onSubmit={(item) => void queue.submit(item.id)}
      />
    </section>
  );
}
