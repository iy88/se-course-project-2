import { useState } from "react";
import { courseAuthoringApi, type CourseDraftView, type CourseDraftBindingsUpdate } from "./api";
import { courseErrorMessage, isDraftConflict } from "./messages";

type Binding = CourseDraftView["bindings"][number];

function BindingRow({
  binding,
  sectionTitles,
  busyId,
  onRemove,
}: {
  binding: Binding;
  sectionTitles: Map<string, string>;
  busyId: string | null;
  onRemove: (bindingId: string) => void;
}) {
  return (
    <li key={binding.bindingId} className="binding-row">
      <div>
        <strong>{binding.materialName}</strong>
        <p className="muted">
          {binding.targetType === "COURSE"
            ? "课程级绑定"
            : `小节绑定：${sectionTitles.get(binding.targetId ?? "") ?? binding.targetId ?? "未知小节"}`}
          {" · "}
          {binding.materialOpenable ? "资料可打开" : "资料当前不可用"}
        </p>
      </div>
      <button
        type="button"
        className="button button-secondary button-sm"
        disabled={busyId !== null}
        onClick={() => onRemove(binding.bindingId)}
      >
        {busyId === binding.bindingId ? "正在移除…" : "移除绑定"}
      </button>
    </li>
  );
}

export function BindingsPanel({
  courseId,
  draft,
  revision,
  onSaved,
  onRefresh,
}: {
  courseId: string;
  draft: CourseDraftView;
  revision: number;
  onSaved: (revision: number) => void;
  onRefresh: () => Promise<unknown>;
}) {
  const [busyId, setBusyId] = useState<string | null>(null);
  const [error, setError] = useState("");
  const [conflict, setConflict] = useState(false);
  const [status, setStatus] = useState("");

  const sectionTitles = new Map<string, string>();
  for (const chapter of draft.chapters) {
    for (const section of chapter.sections) {
      sectionTitles.set(section.sectionId, `${chapter.title} / ${section.title}`);
    }
  }

  async function removeBinding(bindingId: string) {
    if (busyId) return;
    const remaining = draft.bindings.filter((binding) => binding.bindingId !== bindingId);
    const bindings: CourseDraftBindingsUpdate["bindings"] = remaining.map((binding) =>
      binding.targetType === "COURSE"
        ? { targetType: "COURSE", materialId: binding.materialId }
        : {
            targetType: "SECTION",
            targetId: binding.targetId ?? "",
            materialId: binding.materialId,
          },
    );
    setBusyId(bindingId);
    setError("");
    setStatus("");
    setConflict(false);
    try {
      const result = await courseAuthoringApi.saveDraftBindings(courseId, {
        draftRevision: revision,
        bindings,
      });
      onSaved(result.draftRevision);
      setStatus("绑定已更新。");
      await onRefresh();
    } catch (failure) {
      if (isDraftConflict(failure)) {
        setConflict(true);
        await onRefresh();
      } else {
        setError(courseErrorMessage(failure));
      }
    } finally {
      setBusyId(null);
    }
  }

  return (
    <section className="panel" aria-labelledby="draft-bindings-heading">
      <h2 id="draft-bindings-heading">资料绑定</h2>
      <p className="muted">资料绑定整体替换；仍被小节正文引用的绑定不能移除。</p>
      {draft.bindings.length === 0 ? (
        <p className="muted">暂无资料绑定。</p>
      ) : (
        <ul className="binding-list">
          {draft.bindings.map((binding) => (
            <BindingRow
              key={binding.bindingId}
              binding={binding}
              sectionTitles={sectionTitles}
              busyId={busyId}
              onRemove={(bindingId) => void removeBinding(bindingId)}
            />
          ))}
        </ul>
      )}
      {error ? (
        <p className="notice notice-error" role="alert">
          {error}
        </p>
      ) : null}
      {conflict ? (
        <p className="notice notice-error" role="alert">
          草稿已被其他编辑更新，已刷新最新版本，请核对后重试。
        </p>
      ) : null}
      {status ? (
        <p className="notice" role="status">
          {status}
        </p>
      ) : null}
    </section>
  );
}
