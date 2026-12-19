import { useEffect, useState } from "react";
import { courseAuthoringApi, type CourseDraftView } from "./api";
import { CourseCoverEditor } from "./CourseCoverEditor";
import { courseErrorMessage, isDraftConflict } from "./messages";

function MetadataFields({
  name,
  intro,
  busy,
  onNameChange,
  onIntroChange,
}: {
  name: string;
  intro: string;
  busy: boolean;
  onNameChange: (value: string) => void;
  onIntroChange: (value: string) => void;
}) {
  return (
    <div className="form">
      <label className="field">
        <span>课程名称</span>
        <input
          value={name}
          onChange={(event) => onNameChange(event.target.value)}
          disabled={busy}
          maxLength={200}
        />
      </label>
      <label className="field">
        <span>课程简介</span>
        <textarea
          rows={4}
          value={intro}
          onChange={(event) => onIntroChange(event.target.value)}
          disabled={busy}
        />
      </label>
    </div>
  );
}

function MetadataNotices({
  error,
  conflict,
  status,
  onReload,
}: {
  error: string;
  conflict: boolean;
  status: string;
  onReload: () => void;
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
          <span>草稿已被其他编辑更新，你的未保存内容仍保留，请核对后再次保存。</span>
          <button type="button" className="link-button" onClick={onReload}>
            加载最新内容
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

function MetadataSaveActions({
  busy,
  disabled,
  onSave,
  revision,
}: {
  busy: boolean;
  disabled: boolean;
  onSave: () => Promise<void>;
  revision: number;
}) {
  return (
    <>
      <div className="actions">
        <button type="button" className="button" disabled={disabled} onClick={() => void onSave()}>
          {busy ? "正在保存…" : "保存课程信息"}
        </button>
      </div>
      <p className="muted">当前草稿版本：{revision}</p>
    </>
  );
}

export function MetadataEditor({
  courseId,
  draft,
  revision,
  onSaved,
  onRefresh,
  onDirtyChange,
}: {
  courseId: string;
  draft: CourseDraftView;
  revision: number;
  onSaved: (revision: number) => void;
  onRefresh: () => Promise<unknown>;
  onDirtyChange?: (dirty: boolean) => void;
}) {
  const [name, setName] = useState(draft.name);
  const [intro, setIntro] = useState(draft.intro);
  const [saved, setSaved] = useState(() => ({ name: draft.name, intro: draft.intro }));
  const [busy, setBusy] = useState(false);
  const [coverBusy, setCoverBusy] = useState(false);
  const [error, setError] = useState("");
  const [conflict, setConflict] = useState(false);
  const [status, setStatus] = useState("");
  const dirty = name !== saved.name || intro !== saved.intro;

  useEffect(() => {
    onDirtyChange?.(dirty);
  }, [dirty, onDirtyChange]);

  useEffect(() => () => onDirtyChange?.(false), [onDirtyChange]);

  async function save() {
    if (busy || coverBusy) return;
    const trimmedName = name.trim();
    if (trimmedName === "") {
      setError("请填写课程名称。");
      return;
    }
    setBusy(true);
    setError("");
    setStatus("");
    setConflict(false);
    try {
      const result = await courseAuthoringApi.saveDraftMetadata(courseId, {
        name: trimmedName,
        intro,
        draftRevision: revision,
      });
      setName(trimmedName);
      setSaved({ name: trimmedName, intro });
      onSaved(result.draftRevision);
      await onRefresh();
      setStatus("课程信息已保存。");
    } catch (failure) {
      if (isDraftConflict(failure)) {
        setConflict(true);
        await onRefresh();
      } else {
        setError(courseErrorMessage(failure));
      }
    } finally {
      setBusy(false);
    }
  }

  function reloadLatest() {
    setName(draft.name);
    setIntro(draft.intro);
    setSaved({ name: draft.name, intro: draft.intro });
    setConflict(false);
    setError("");
  }

  return (
    <section className="panel" aria-labelledby="draft-metadata-heading">
      <h2 id="draft-metadata-heading">课程信息</h2>
      <MetadataFields
        name={name}
        intro={intro}
        busy={busy || coverBusy}
        onNameChange={setName}
        onIntroChange={setIntro}
      />
      <CourseCoverEditor
        courseId={courseId}
        draft={draft}
        revision={revision}
        disabled={busy}
        onBusyChange={setCoverBusy}
        onSaved={onSaved}
        onRefresh={onRefresh}
      />
      <MetadataNotices error={error} conflict={conflict} status={status} onReload={reloadLatest} />
      <MetadataSaveActions
        busy={busy}
        disabled={busy || coverBusy}
        onSave={save}
        revision={revision}
      />
    </section>
  );
}
