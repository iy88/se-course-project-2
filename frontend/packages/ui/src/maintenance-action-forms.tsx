import { useState, type FormEvent } from "react";
import type { MaintenanceActionRunner } from "./maintenance-action-controller";
import {
  accountIdFromInput,
  assignFallbackActionBody,
  completeActionBody,
  requestTransferActionBody,
  trimmedNote,
  updateProgressActionBody,
} from "./maintenance-action-payload";
import type { MaintenanceItem } from "./maintenance-types";

export type MaintenanceAccountOption = { accountId: string; displayName: string };

export type MaintenanceTargetOptions = {
  teachers?: readonly MaintenanceAccountOption[];
  teachersLoading?: boolean;
  teachersError?: boolean;
  maintainers?: readonly MaintenanceAccountOption[];
  maintainersLoading?: boolean;
  maintainersError?: boolean;
};

function TargetPicker({
  selectLabel,
  inputLabel,
  options,
  loading,
  loadFailed,
  value,
  onChange,
  disabled,
}: {
  selectLabel: string;
  inputLabel: string;
  options: readonly MaintenanceAccountOption[];
  loading?: boolean;
  loadFailed?: boolean;
  value: string;
  onChange: (value: string) => void;
  disabled: boolean;
}) {
  if (loading) {
    return (
      <p className="panel-hint" role="status">
        正在加载可选账号…
      </p>
    );
  }
  if (options.length > 0) {
    return (
      <label className="field">
        <span>{selectLabel}</span>
        <select
          value={value}
          onChange={(event) => onChange(event.target.value)}
          disabled={disabled}
        >
          <option value="">请选择</option>
          {options.map((option) => (
            <option key={option.accountId} value={option.accountId}>
              {option.displayName}（{option.accountId}）
            </option>
          ))}
        </select>
      </label>
    );
  }
  return (
    <label className="field">
      <span>{inputLabel}</span>
      <input
        value={value}
        onChange={(event) => onChange(event.target.value)}
        disabled={disabled}
        placeholder="输入账号 UUID"
      />
      {loadFailed ? (
        <span className="panel-hint">可选账号列表暂不可用，请填写账号 ID。</span>
      ) : null}
    </label>
  );
}

function TargetActionForm({
  heading,
  selectLabel,
  inputLabel,
  options,
  loading,
  loadFailed,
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
  inputLabel: string;
  options: readonly MaintenanceAccountOption[];
  loading?: boolean;
  loadFailed?: boolean;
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
      <h4>{heading}</h4>
      <TargetPicker
        selectLabel={selectLabel}
        inputLabel={inputLabel}
        options={options}
        loading={loading}
        loadFailed={loadFailed}
        value={value}
        onChange={onChange}
        disabled={disabled}
      />
      <div className="actions">
        <button type="submit" className="button" disabled={disabled}>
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
  const options = targets?.teachers ?? [];

  function submit() {
    const accountId = accountIdFromInput(target);
    if (!accountId) {
      runner.setError("请选择或填写有效的教师账号 ID。");
      return;
    }
    void runner.runAction(
      "ASSIGN_FALLBACK",
      assignFallbackActionBody(item.revision, accountId),
      () => setTarget(""),
    );
  }

  return (
    <TargetActionForm
      heading="管理员指派"
      selectLabel="指派教师"
      inputLabel="目标教师账号 ID"
      options={options}
      loading={targets?.teachersLoading}
      loadFailed={targets?.teachersError}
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
  targets,
  runner,
}: {
  item: MaintenanceItem;
  targets?: MaintenanceTargetOptions;
  runner: MaintenanceActionRunner;
}) {
  const [target, setTarget] = useState("");
  const maintainers = (targets?.maintainers ?? []).filter(
    (entry) => entry.accountId !== item.assignee?.accountId,
  );

  function submit() {
    const accountId = accountIdFromInput(target);
    if (!accountId) {
      runner.setError("请选择或填写有效的维护人账号 ID。");
      return;
    }
    void runner.runAction(
      "REQUEST_TRANSFER",
      requestTransferActionBody(item.revision, accountId),
      () => setTarget(""),
    );
  }

  return (
    <TargetActionForm
      heading="指定移交"
      selectLabel="目标维护人"
      inputLabel="目标维护人账号 ID"
      options={maintainers}
      loading={targets?.maintainersLoading}
      loadFailed={targets?.maintainersError}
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
