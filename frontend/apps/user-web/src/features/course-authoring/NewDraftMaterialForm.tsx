import { useRef, useState, type FormEvent } from "react";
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
}: {
  file: File | null;
  disabled: boolean;
  onChoose: (file: File | null) => void;
}) {
  const fileInput = useRef<HTMLInputElement>(null);
  return (
    <div className="field">
      <span>文件</span>
      <div className="file-picker">
        <button
          type="button"
          className="button"
          disabled={disabled}
          onClick={() => fileInput.current?.click()}
        >
          选择文件
        </button>
        <span className="muted file-picker-hint">
          {file ? file.name : "支持 PDF、DOCX、PPTX、XLSX、PNG、JPG"}
        </span>
        <input
          ref={fileInput}
          type="file"
          className="visually-hidden"
          disabled={disabled}
          onChange={(event) => {
            onChoose(event.currentTarget.files?.[0] ?? null);
            event.currentTarget.value = "";
          }}
        />
      </div>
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
      <MaterialFields
        name={name}
        versionNote={versionNote}
        disabled={disabled}
        onNameChange={setName}
        onVersionNoteChange={setVersionNote}
      />
      <MaterialFileField file={file} disabled={disabled} onChoose={chooseFile} />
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
