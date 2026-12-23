import { AccountPicker, type AccountSearch, type AccountOption } from "./account-picker";
import { useState, type FormEvent } from "react";
import type { MaintenanceActionRunner } from "./maintenance-action-controller";
import {
  assignFallbackActionBody,
  completeActionBody,
  requestTransferActionBody,
  trimmedNote,
  updateProgressActionBody,
} from "./maintenance-action-payload";
import type { MaintenanceItem } from "./maintenance-types";

export type MaintenanceTargetOptions = { searchTeachers: AccountSearch };

function TargetActionForm({
  heading,
  selectLabel,
  options,
  search,
  value,
  onChange,
  disabled,
  submitting,
  idleLabel,
  busyLabel,
  onSubmit,
}: {
  heading: string;
  selectLabel: string;
  options?: readonly AccountOption[];
  search?: AccountSearch;
  value: string;
  onChange: (value: string) => void;
  disabled: boolean;
  submitting: boolean;
  idleLabel: string;
  busyLabel: string;
  onSubmit: () => void;
}) {
  const unavailable =
    disabled || !value || (!search && !options?.some((option) => option.accountId === value));

  function submit(event: FormEvent<HTMLFormElement>) {
    event.preventDefault();
    if (unavailable) return;
    onSubmit();
  }
  return (
    <form className="form maintenance-action-form" onSubmit={submit}>
      <h4>{heading}</h4>
      <AccountPicker
        label={selectLabel}
        {...(search ? { search } : { options: options ?? [] })}
        value={value}
        onChange={onChange}
        disabled={disabled}
      />
      <div className="actions">
        <button type="submit" className="button" disabled={unavailable}>
          {submitting ? busyLabel : idleLabel}
        </button>
      </div>
    </form>
  );
}

function NoteActionForm({
  label,
  rows,
  maxLength,
  value,
  onChange,
  disabled,
  submitting,
  idleLabel,
  busyLabel,
  onSubmit,
}: {
  label: string;
  rows: number;
  maxLength: number;
  value: string;
  onChange: (value: string) => void;
  disabled: boolean;
  submitting: boolean;
  idleLabel: string;
  busyLabel: string;
  onSubmit: () => void;
}) {
  function submit(event: FormEvent<HTMLFormElement>) {
    event.preventDefault();
    onSubmit();
  }
  return (
    <form className="form maintenance-action-form" onSubmit={submit}>
      <label className="field field-wide">
        <span>{label}</span>
        <textarea
          rows={rows}
          maxLength={maxLength}
          value={value}
          onChange={(event) => onChange(event.target.value)}
          disabled={disabled}
        />
      </label>
      <div className="actions">
        <button type="submit" className="button" disabled={disabled}>
          {submitting ? busyLabel : idleLabel}
        </button>
      </div>
    </form>
  );
}

export function AssignActionForm({
  item,
  targets,
  runner,
}: {
  item: MaintenanceItem;
  targets?: MaintenanceTargetOptions;
  runner: MaintenanceActionRunner;
}) {
  const [target, setTarget] = useState("");

  function submit() {
    if (target === "") {
      runner.setError("请选择指派教师。");
      return;
    }
    void runner.runAction("ASSIGN_FALLBACK", assignFallbackActionBody(item.revision, target), () =>
      setTarget(""),
    );
  }

  return (
    <TargetActionForm
      heading="管理员指派"
      selectLabel="指派教师"
      search={targets?.searchTeachers}
      value={target}
      onChange={setTarget}
      disabled={runner.disabled}
      submitting={runner.busyAction === "ASSIGN_FALLBACK"}
      idleLabel="指派教师"
      busyLabel="正在指派…"
      onSubmit={submit}
    />
  );
}

export function ProgressActionForm({
  item,
  runner,
}: {
  item: MaintenanceItem;
  runner: MaintenanceActionRunner;
}) {
  const [progress, setProgress] = useState("");

  function submit() {
    const value = trimmedNote(progress);
    if (value === undefined) {
      runner.setError("请填写处理进展。");
      return;
    }
    void runner.runAction("UPDATE_PROGRESS", updateProgressActionBody(item.revision, value), () =>
      setProgress(""),
    );
  }

  return (
    <NoteActionForm
      label="处理进展"
      rows={2}
      maxLength={2000}
      value={progress}
      onChange={setProgress}
      disabled={runner.disabled}
      submitting={runner.busyAction === "UPDATE_PROGRESS"}
      idleLabel="更新进展"
      busyLabel="正在更新…"
      onSubmit={submit}
    />
  );
}

export function CompleteActionForm({
  item,
  runner,
}: {
  item: MaintenanceItem;
  runner: MaintenanceActionRunner;
}) {
  const [conclusion, setConclusion] = useState("");

  function submit() {
    const value = trimmedNote(conclusion);
    if (value === undefined) {
      runner.setError("请填写办结结论。");
      return;
    }
    void runner.runAction("COMPLETE", completeActionBody(item.revision, value), () =>
      setConclusion(""),
    );
  }

  return (
    <NoteActionForm
      label="办结结论"
      rows={3}
      maxLength={2000}
      value={conclusion}
      onChange={setConclusion}
      disabled={runner.disabled}
      submitting={runner.busyAction === "COMPLETE"}
      idleLabel="办结事项"
      busyLabel="正在办结…"
      onSubmit={submit}
    />
  );
}

export function TransferRequestForm({
  item,
  runner,
}: {
  item: MaintenanceItem;
  runner: MaintenanceActionRunner;
}) {
  const [target, setTarget] = useState("");
  const maintainers = (item.transferCandidates ?? []).filter(
    (entry) => entry.accountId !== item.assignee?.accountId,
  );

  if (!maintainers.length) {
    return (
      <section className="maintenance-action-form">
        <h4>指定移交</h4>
        <p className="panel-hint" role="status">
          本课程暂无其他可接收移交的维护人。
        </p>
      </section>
    );
  }

  function submit() {
    if (target === "") {
      runner.setError("请选择目标维护人。");
      return;
    }
    void runner.runAction(
      "REQUEST_TRANSFER",
      requestTransferActionBody(item.revision, target),
      () => setTarget(""),
    );
  }

  return (
    <TargetActionForm
      heading="指定移交"
      selectLabel="目标维护人"
      options={maintainers}
      value={target}
      onChange={setTarget}
      disabled={runner.disabled}
      submitting={runner.busyAction === "REQUEST_TRANSFER"}
      idleLabel="发起移交"
      busyLabel="正在发起…"
      onSubmit={submit}
    />
  );
}
