import { useId, useState } from "react";
import type { QaGenerationOptionsControlProps } from "@project2/api-client";
import {
  defaultGenerationOptionsDraft,
  isUnsupportedOptionError,
  normalizeOptionsForCapabilities,
  type QaGenerationCapabilities,
  type QaGenerationOptionsDraft,
} from "@project2/api-client";
import { QaGenerationOptionsControl } from "./QaGenerationOptionsControl";

export type QaComposerProps = {
  value: string;
  onChange: (value: string) => void;
  onSubmit: (options: QaGenerationOptionsDraft) => void | Promise<void>;
  options?: QaGenerationOptionsDraft;
  onOptionsChange?: (options: QaGenerationOptionsDraft) => void;
  capabilities?: QaGenerationCapabilities | null;
  disabled?: boolean;
  busy?: boolean;
  readOnly?: boolean;
  submitting?: boolean;
  error?: unknown;
  placeholder?: string;
  submitLabel?: string;
  cancelLabel?: string;
  onCancel?: () => void;
  allowEmpty?: boolean;
  maxLength?: number;
};

function errorMessage(error: unknown): string | null {
  if (error === null || error === undefined) return null;
  if (isUnsupportedOptionError(error)) {
    return "当前模型不支持所选生成选项，请改用供应商默认或已提供的档位。";
  }
  if (typeof error === "string" && error.trim() !== "") return error;
  if (typeof error === "object" && error !== null && "message" in error) {
    const message = (error as { message?: unknown }).message;
    if (typeof message === "string" && message.trim() !== "") return message;
  }
  return "提交失败，请重试。";
}

/**
 * Real QA input area with controlled generation options. Session and mutation wiring stay with the
 * workspace owner; this component only emits the draft/options and prevents unsupported values.
 */
export function QaComposer({
  value,
  onChange,
  onSubmit,
  options,
  onOptionsChange,
  capabilities,
  disabled = false,
  busy = false,
  readOnly = false,
  submitting = false,
  error,
  placeholder = "输入问题…",
  submitLabel = "发送",
  cancelLabel = "取消",
  onCancel,
  allowEmpty = false,
  maxLength,
}: QaComposerProps) {
  const [internalOptions, setInternalOptions] = useState<QaGenerationOptionsDraft>(
    defaultGenerationOptionsDraft,
  );
  const inputId = useId();
  const currentOptions = options ?? internalOptions;
  const effectiveOptions = normalizeOptionsForCapabilities(currentOptions, capabilities);
  const locked = disabled || busy || readOnly || submitting;
  const canSubmit = !locked && (allowEmpty || value.trim().length > 0);
  const message = errorMessage(error);

  function updateOptions(next: QaGenerationOptionsDraft) {
    const normalized = normalizeOptionsForCapabilities(next, capabilities);
    if (options === undefined) setInternalOptions(normalized);
    onOptionsChange?.(normalized);
  }

  return (
    <form
      className="qa-composer"
      onSubmit={(event) => {
        event.preventDefault();
        if (!canSubmit) return;
        void onSubmit(effectiveOptions);
      }}
    >
      <label className="qa-composer-label" htmlFor={inputId}>
        问题
      </label>
      <textarea
        id={inputId}
        className="qa-composer-input"
        value={value}
        placeholder={placeholder}
        readOnly={readOnly || busy || submitting}
        disabled={disabled}
        maxLength={maxLength}
        rows={4}
        onChange={(event) => onChange(event.target.value)}
      />
      <QaGenerationOptionsControl
        value={effectiveOptions}
        capabilities={capabilities}
        disabled={locked}
        onChange={updateOptions}
      />
      {message ? (
        <p className="qa-composer-error" role="alert">
          {message}
        </p>
      ) : null}
      {busy ? (
        <p className="qa-composer-busy" role="status">
          正在生成，完成前不能再次提交或修改选项。
        </p>
      ) : null}
      {readOnly ? (
        <p className="qa-composer-readonly" role="note">
          当前会话已归档，仅可查看历史，不能继续提问或修改选项。
        </p>
      ) : null}
      <div className="qa-composer-actions">
        {onCancel ? (
          <button type="button" onClick={onCancel} disabled={submitting}>
            {cancelLabel}
          </button>
        ) : null}
        <button type="submit" disabled={!canSubmit}>
          {submitting ? "提交中…" : submitLabel}
        </button>
      </div>
    </form>
  );
}

export type { QaGenerationOptionsControlProps };
