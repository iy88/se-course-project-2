import { useState, type FormEvent } from "react";
import type { PickerMaterialRow } from "./api";
import { createDraftMaterialAndUpload } from "./draftMaterialUpload";
import { courseErrorMessage } from "./messages";

function MaterialFields({
  name,
  versionNote,
  disabled,
  onNameChange,
  onVersionNoteChange,
}: {
  name: string;
  versionNote: string;
  disabled: boolean;
  onNameChange: (value: string) => void;
  onVersionNoteChange: (value: string) => void;
}) {
  return (
    <>
      <label className="field">
        <span>资料名称</span>
        <input
          value={name}
          onChange={(event) => onNameChange(event.target.value)}
          disabled={disabled}
          maxLength={200}
          placeholder="输入资料名称"
        />
      </label>
      <label className="field">
        <span>版本说明（可选）</span>
        <input
          value={versionNote}
          onChange={(event) => onVersionNoteChange(event.target.value)}
          disabled={disabled}
          maxLength={500}
          placeholder="填写版本说明"
        />
      </label>
    </>
  );
}

function MaterialFileField({
  file,
  disabled,
  onChoose,
  onError,
}: {
  file: File | null;
  disabled: boolean;
  onChoose: (file: File | null) => void;
  onError: (message: string) => void;
}) {
  const [dragging, setDragging] = useState(false);
  function select(files: FileList | null) {
    if (disabled || !files?.length) return;
    if (files.length !== 1) {
      onError("每次只能上传一个文件。");
      return;
    }
    const selected = files[0];
    if (!selected || !/\.(?:pdf|docx|pptx|xlsx|png|jpe?g)$/iu.test(selected.name)) {
      onError("请选择支持的文件格式。");
      return;
    }
    onChoose(selected);
  }
  return (
    <div className="material-file">
      <label
        className={`material-dropzone${dragging ? " is-dragging" : ""}`}
        onDragOver={(event) => {
          event.preventDefault();
          if (!disabled && event.dataTransfer.types.includes("Files")) {
            event.dataTransfer.dropEffect = "copy";
            setDragging(true);
          }
        }}
        onDragLeave={() => setDragging(false)}
        onDrop={(event) => {
          event.preventDefault();
          setDragging(false);
          select(event.dataTransfer.files);
        }}
      >
        <input
          type="file"
          className="visually-hidden"
          disabled={disabled}
          accept=".pdf,.docx,.pptx,.xlsx,.png,.jpg,.jpeg"
          aria-label="选择文件"
          onChange={(event) => {
            select(event.currentTarget.files);
            event.currentTarget.value = "";
          }}
        />
        <svg
          aria-hidden="true"
          width="28"
          height="28"
          viewBox="0 0 24 24"
          fill="none"
          stroke="currentColor"
          strokeWidth="1.6"
          strokeLinecap="round"
          strokeLinejoin="round"
        >
          <path d="M12 16V3m-5 5 5-5 5 5M4 14v5a2 2 0 0 0 2 2h12a2 2 0 0 0 2-2v-5" />
        </svg>
        <strong>
          {dragging ? (
            "松开以选择文件"
          ) : file ? (
            file.name
          ) : (
            <>
              拖拽文件到这里，或<span>选择文件</span>
            </>
          )}
        </strong>
        <small>
          {file
            ? `${Math.ceil(file.size / 1024)} KB · 点击或拖拽替换`
            : "PDF、DOCX、PPTX、XLSX、PNG、JPG"}
        </small>
      </label>
      {file ? (
        <button
          className="link-button"
          type="button"
          disabled={disabled}
          onClick={() => onChoose(null)}
        >
          移除文件
        </button>
      ) : null}
    </div>
  );
}

export function NewDraftMaterialForm({
  courseId,
  busy,
  onCreated,
  onCancel,
}: {
  courseId: string;
  busy: boolean;
  onCreated: (row: PickerMaterialRow) => void;
  onCancel: () => void;
}) {
  const [name, setName] = useState("");
  const [versionNote, setVersionNote] = useState("");
  const [file, setFile] = useState<File | null>(null);
  const [key, setKey] = useState(() => crypto.randomUUID());
  const [working, setWorking] = useState(false);
  const [progress, setProgress] = useState(0);
  const [error, setError] = useState("");

  function chooseFile(next: File | null) {
    if (!name.trim() || name === file?.name.replace(/\.[^.]+$/u, "").slice(0, 200)) {
      setName(next?.name.replace(/\.[^.]+$/u, "").slice(0, 200) ?? "");
    }
    setFile(next);
    setKey(crypto.randomUUID());
    setError("");
  }

  async function submit(event: FormEvent<HTMLFormElement>) {
    event.preventDefault();
    if (working || busy) return;
    if (name.trim() === "") {
      setError("请填写资料名称。");
      return;
    }
    if (!file) {
      setError("请选择要上传的文件。");
      return;
    }
    setWorking(true);
    setProgress(0);
    setError("");
    try {
      const row = await createDraftMaterialAndUpload(
        courseId,
        name.trim(),
        versionNote.trim(),
        file,
        key,
        setProgress,
      );
      onCreated(row);
    } catch (failure) {
      setError(courseErrorMessage(failure, "资料上传或确认失败，请重试。"));
    } finally {
      setWorking(false);
    }
  }

  const disabled = working || busy;
  return (
    <form className="form" onSubmit={(event) => void submit(event)} aria-label="新建资料">
      <MaterialFileField file={file} disabled={disabled} onChoose={chooseFile} onError={setError} />
      <MaterialFields
        name={name}
        versionNote={versionNote}
        disabled={disabled}
        onNameChange={setName}
        onVersionNoteChange={setVersionNote}
      />
      {working ? (
        <p className="muted" role="status">
          正在上传并确认文件… {progress}%
        </p>
      ) : null}
      {error ? (
        <p className="notice notice-error" role="alert">
          {error}
        </p>
      ) : null}
      <div className="actions">
        <button type="submit" className="button button-primary" disabled={disabled}>
          {working ? "正在上传…" : "上传并确认"}
        </button>
        <button
          type="button"
          className="button button-secondary"
          disabled={disabled}
          onClick={onCancel}
        >
          取消
        </button>
      </div>
    </form>
  );
}
