import { useEffect, useRef, useState } from "react";
import { courseAuthoringApi, type CourseCoverUploadTicket, type CourseDraftView } from "./api";
import { courseErrorMessage, isDraftConflict } from "./messages";

const MAX_BYTES = 5 * 1024 * 1024;
const MEDIA_TYPES = ["image/jpeg", "image/png"];

async function putCoverObject(file: File, ticket: CourseCoverUploadTicket) {
  let response: Response | undefined;
  try {
    response = await fetch(ticket.putUrl, {
      method: "PUT",
      body: file,
      headers: ticket.requiredHeaders,
      credentials: "omit",
      redirect: "error",
      referrerPolicy: "no-referrer",
      signal: AbortSignal.timeout(45_000),
    });
  } catch {
    // Confirmation is authoritative when the signed PUT response is lost.
  }
  if (response && !response.ok && response.status < 500 && ![409, 412].includes(response.status)) {
    throw new Error("封面图片上传未完成，请重新选择图片。");
  }
}

async function uploadAndSave(courseId: string, file: File, revision: number) {
  const ticket = await courseAuthoringApi.beginCoverUpload(courseId, {
    sizeBytes: file.size,
    mediaType: file.type as "image/jpeg" | "image/png",
  });
  await putCoverObject(file, ticket);
  return courseAuthoringApi.saveDraftCover(courseId, {
    draftRevision: revision,
    uploadId: ticket.uploadId,
    mediaType: ticket.mediaType,
  });
}

function CoverView({
  cover,
  busy,
  disabled,
  error,
  conflict,
  status,
  onFile,
  onRemove,
  onRefresh,
}: {
  cover: string | null;
  busy: boolean;
  disabled: boolean;
  error: string;
  conflict: boolean;
  status: string;
  onFile: (file: File) => void;
  onRemove: () => void;
  onRefresh: () => Promise<unknown>;
}) {
  const input = useRef<HTMLInputElement>(null);
  return (
    <div className="field">
      <span>课程封面</span>
      <div className="cover-editor">
        {cover ? (
          <img className="cover-editor-preview" src={cover} alt="当前课程封面" />
        ) : (
          <div className="cover-editor-empty">尚未设置课程封面</div>
        )}
        <div className="cover-editor-actions">
          <button
            type="button"
            className="button button-secondary"
            disabled={disabled || busy}
            onClick={() => input.current?.click()}
          >
            {busy ? "正在处理封面…" : cover ? "更换封面" : "选择封面图片"}
          </button>
          {cover ? (
            <button
              type="button"
              className="button button-secondary"
              disabled={disabled || busy}
              onClick={onRemove}
            >
              移除封面
            </button>
          ) : null}
          <input
            ref={input}
            className="visually-hidden"
            type="file"
            accept="image/jpeg,image/png"
            aria-label="课程封面文件"
            disabled={disabled || busy}
            onChange={(event) => {
              const file = event.target.files?.[0];
              event.target.value = "";
              if (file) onFile(file);
            }}
          />
        </div>
        <p className="muted">支持 JPG、PNG，文件不超过 5 MB。</p>
      </div>
      {error ? (
        <p className="notice notice-error" role="alert">
          {error}
        </p>
      ) : null}
      {conflict ? (
        <div className="notice notice-error" role="alert">
          <span>草稿已被其他编辑更新，请刷新核对后重试。</span>
          <button
            type="button"
            className="link-button"
            onClick={() => {
              void onRefresh();
            }}
          >
            刷新草稿
          </button>
        </div>
      ) : null}
      {status ? (
        <p className="notice" role="status">
          {status}
        </p>
      ) : null}
    </div>
  );
}

export function CourseCoverEditor({
  courseId,
  draft,
  revision,
  disabled,
  onBusyChange,
  onSaved,
  onRefresh,
}: {
  courseId: string;
  draft: CourseDraftView;
  revision: number;
  disabled: boolean;
  onBusyChange: (busy: boolean) => void;
  onSaved: (revision: number) => void;
  onRefresh: () => Promise<unknown>;
}) {
  const [busy, setBusy] = useState(false);
  const [error, setError] = useState("");
  const [conflict, setConflict] = useState(false);
  const [status, setStatus] = useState("");

  useEffect(() => {
    onBusyChange(busy);
    return () => onBusyChange(false);
  }, [busy, onBusyChange]);

  async function handleFailure(failure: unknown, fallback: string) {
    if (isDraftConflict(failure)) {
      setConflict(true);
      await onRefresh();
    } else if (failure instanceof Error && failure.name === "Error" && failure.message) {
      setError(failure.message);
    } else {
      setError(courseErrorMessage(failure, fallback));
    }
  }

  async function upload(file: File) {
    if (busy || disabled) return;
    if (!MEDIA_TYPES.includes(file.type)) {
      setError("请选择 JPG 或 PNG 封面图片。");
      return;
    }
    if (file.size < 1 || file.size > MAX_BYTES) {
      setError("封面图片不能超过 5 MB。");
      return;
    }
    setBusy(true);
    setError("");
    setStatus("");
    setConflict(false);
    try {
      const result = await uploadAndSave(courseId, file, revision);
      onSaved(result.draftRevision);
      await onRefresh();
      setStatus("课程封面已更新。");
    } catch (failure) {
      await handleFailure(failure, "课程封面保存失败，请重试。");
    } finally {
      setBusy(false);
    }
  }

  async function remove() {
    if (busy || disabled || !draft.cover) return;
    setBusy(true);
    setError("");
    setStatus("");
    setConflict(false);
    try {
      const result = await courseAuthoringApi.saveDraftCover(courseId, {
        draftRevision: revision,
        uploadId: null,
        mediaType: null,
      });
      onSaved(result.draftRevision);
      await onRefresh();
      setStatus("课程封面已移除。");
    } catch (failure) {
      await handleFailure(failure, "课程封面移除失败，请重试。");
    } finally {
      setBusy(false);
    }
  }

  return (
    <CoverView
      cover={draft.cover}
      busy={busy}
      disabled={disabled}
      error={error}
      conflict={conflict}
      status={status}
      onFile={(file) => void upload(file)}
      onRemove={() => void remove()}
      onRefresh={onRefresh}
    />
  );
}
