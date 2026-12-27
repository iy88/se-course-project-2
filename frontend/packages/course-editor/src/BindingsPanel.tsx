import { useState } from "react";
import type { CourseDraftView } from "./api";
import { useBindingsPanelActions } from "./bindingsPanelState";
import { DraftMaterialsPanel } from "./DraftMaterialsPanel";
import { MaterialPicker } from "./MaterialPicker";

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
            : binding.targetId === null
              ? "小节绑定：目标小节缺失"
              : `小节绑定：${sectionTitles.get(binding.targetId) ?? binding.targetId}`}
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

function BindingTargetSelect({
  draft,
  target,
  busy,
  onTargetChange,
  onOpenPicker,
}: {
  draft: CourseDraftView;
  target: string;
  busy: boolean;
  onTargetChange: (target: string) => void;
  onOpenPicker: () => void;
}) {
  return (
    <div className="inline-form binding-add-row">
      <label className="field field-grow">
        <span>绑定范围</span>
        <select
          value={target}
          onChange={(event) => onTargetChange(event.target.value)}
          disabled={busy}
        >
          <option value="COURSE">课程级绑定</option>
          {draft.chapters.flatMap((chapter) =>
            chapter.sections.map((section) => (
              <option key={section.sectionId} value={`SECTION:${section.sectionId}`}>
                小节：{chapter.title} / {section.title}
              </option>
            )),
          )}
        </select>
      </label>
      <button type="button" className="button" disabled={busy} onClick={onOpenPicker}>
        {busy ? "正在添加…" : "添加资料"}
      </button>
    </div>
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
  const [target, setTarget] = useState("COURSE");
  const [pickerOpen, setPickerOpen] = useState(false);
  const actions = useBindingsPanelActions(
    { courseId, draft, revision, onSaved, onRefresh },
    target,
  );
  const sectionTitles = new Map<string, string>();
  for (const chapter of draft.chapters) {
    for (const section of chapter.sections) {
      sectionTitles.set(section.sectionId, `${chapter.title} / ${section.title}`);
    }
  }
  return (
    <section className="panel" aria-labelledby="draft-bindings-heading">
      <h2 id="draft-bindings-heading">资料绑定</h2>
      {draft.bindings.length > 0 ? <p className="muted">仍被小节正文引用的绑定不能移除。</p> : null}
      {draft.materials?.length ? (
        <DraftMaterialsPanel draft={draft} mode="manage" onRefresh={onRefresh} />
      ) : null}
      <BindingTargetSelect
        draft={draft}
        target={target}
        busy={actions.busyId !== null}
        onTargetChange={setTarget}
        onOpenPicker={() => setPickerOpen(true)}
      />
      {draft.bindings.length === 0 ? (
        <p className="muted">暂无资料绑定。</p>
      ) : (
        <ul className="binding-list">
          {draft.bindings.map((binding) => (
            <BindingRow
              key={binding.bindingId}
              binding={binding}
              sectionTitles={sectionTitles}
              busyId={actions.busyId}
              onRemove={(bindingId) => void actions.removeBinding(bindingId)}
            />
          ))}
        </ul>
      )}
      {actions.error ? (
        <p className="notice notice-error" role="alert">
          {actions.error}
        </p>
      ) : null}
      {actions.conflict ? (
        <p className="notice notice-error" role="alert">
          草稿已被其他编辑更新，已刷新最新版本，请核对后重试。
        </p>
      ) : null}
      {actions.status ? (
        <p className="notice" role="status">
          {actions.status}
        </p>
      ) : null}
      {pickerOpen ? (
        <MaterialPicker
          courseId={courseId}
          contentId={draft.contentId}
          draftRevision={revision}
          busy={actions.busyId !== null}
          onSelect={(material) => {
            setPickerOpen(false);
            void actions.addBinding(material);
          }}
          onClose={() => setPickerOpen(false)}
        />
      ) : null}
    </section>
  );
}
