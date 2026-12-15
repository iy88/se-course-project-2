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
  return (
    <li className="material-upload-item">
      <div className="material-upload-head">
        <span className="material-upload-name">{item.file.name}</span>
        <span className="muted">{formatFileSize(item.file.size)}</span>
      </div>
      <p role="status">
        {stageLabels[item.stage]}
        {(item.stage === "hashing" || item.stage === "uploading") && item.progress > 0
          ? `（${item.progress}%）`
          : ""}
      </p>
      {item.stage === "failed" && item.error ? (
        <p className="notice notice-error" role="alert">
          {item.error}
        </p>
      ) : null}
      <div className="actions">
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
  onChoose,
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
  onChoose: () => void;
}) {
  return (
    <>
      <div className="actions">
        <label className="material-checkbox">
          <input
            type="radio"
            name="materialMode"
            checked={mode === "new"}
            onChange={() => onMode("new")}
          />
          <span>新建资料</span>
        </label>
        <label className="material-checkbox">
          <input
            type="radio"
            name="materialMode"
            checked={mode === "version"}
            onChange={() => onMode("version")}
          />
          <span>为已有资料上传新版本</span>
        </label>
      </div>
      {mode === "new" ? (
        <label className="field">
          <span>资料名称（多文件时附加文件名）</span>
          <input value={baseName} onChange={(event) => onBaseName(event.target.value)} />
        </label>
      ) : (
        <label className="field">
          <span>资料</span>
          <select
            value={materialId ?? ""}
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
        <input value={versionNote} onChange={(event) => onVersionNote(event.target.value)} />
      </label>
      <label className="field">
        <span>{mode === "new" ? "选择文件（可多选）" : "选择文件（一次一个）"}</span>
        <input
          ref={fileInput}
          type="file"
          multiple={mode === "new"}
          disabled={running}
          onChange={onChoose}
        />
      </label>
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

  function start() {
    if (versionNote.trim() === "") {
      setProblem("请填写版本说明。");
      return;
    }
    const files = fileInput.current?.files ? Array.from(fileInput.current.files) : [];
    if (files.length === 0) {
      setProblem("请选择要上传的文件。");
      return;
    }
    if (mode === "version" && files.length > 1) {
      setProblem("为已有资料上传新版本时一次只能选择一个文件。");
      return;
    }
    setProblem(undefined);
    if (fileInput.current) fileInput.current.value = "";
    void queue.start(files, { mode, materialId, versionNote }, baseName);
  }

  return (
    <section className="panel" aria-labelledby="material-upload-title">
      <div className="panel-heading">
        <h3 id="material-upload-title">上传与版本</h3>
      </div>
      <p className="panel-hint">
        计算 SHA-256 后申请上传票据，直接上传到存储并确认；只有确认成功的文件才能送审。
      </p>
      <UploadFields
        mode={mode}
        onMode={setMode}
        baseName={baseName}
        onBaseName={setBaseName}
        versionNote={versionNote}
        onVersionNote={setVersionNote}
        rows={rows}
        materialId={materialId}
        onNavigate={onNavigate}
        fileInput={fileInput}
        running={queue.running}
        onChoose={() => setProblem(undefined)}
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
          disabled={queue.running}
          onClick={start}
        >
          {queue.running ? "正在处理…" : "开始上传"}
        </button>
      </div>
      <UploadQueue
        items={queue.items}
        onRetry={(item) => void queue.retry(item.id, { mode, materialId, versionNote })}
        onSubmit={(item) => void queue.submit(item.id)}
      />
    </section>
  );
}
