import { useEffect, useId, useRef, useState } from "react";
import {
  defaultGenerationOptionsDraft,
  normalizeOptionsForCapabilities,
  supportedThinkingLevels,
  type QaGenerationOptionsControlProps,
} from "@project2/api-client";
import { QueryRewriteIcon, RefreshIcon } from "./icons";
import { QaThinkingScale, thinkingScaleLabel } from "./QaThinkingScale";
import "./qa-generation-options.css";

export function QaGenerationOptionsControl(props: QaGenerationOptionsControlProps) {
  const { disabled = false, value } = props;
  const id = useId();
  const [open, setOpen] = useState(false);
  const root = useRef<HTMLDivElement>(null);
  const trigger = useRef<HTMLButtonElement>(null);
  useEffect(() => {
    if (!open) return;
    function dismiss(event: Event) {
      if (event.target instanceof Node && !root.current?.contains(event.target)) setOpen(false);
    }
    function escape(event: KeyboardEvent) {
      if (event.key === "Escape") {
        setOpen(false);
        trigger.current?.focus();
      }
    }
    document.addEventListener("click", dismiss);
    document.addEventListener("focusin", dismiss);
    document.addEventListener("keydown", escape);
    return () => {
      document.removeEventListener("click", dismiss);
      document.removeEventListener("focusin", dismiss);
      document.removeEventListener("keydown", escape);
    };
  }, [open]);
  const level = value.thinkingLevel;
  const current = level === null ? null : thinkingScaleLabel(level);
  const triggerLabel = level === "OFF" ? "关闭思考" : current ? `思考 · ${current}` : "生成选项";

  return (
    <div className="qa-options" ref={root}>
      <button
        type="button"
        className="qa-option-toggle"
        aria-label={`生成选项${current ? `，思考强度${current}` : ""}${value.queryRewriteEnabled ? "，查询改写已开启" : ""}`}
        title="生成选项"
        ref={trigger}
        aria-expanded={open}
        aria-controls={id}
        onClick={() => setOpen(!open)}
        disabled={disabled}
      >
        <svg
          width="16"
          height="16"
          viewBox="0 0 24 24"
          fill="none"
          stroke="currentColor"
          strokeWidth="1.8"
          strokeLinecap="round"
          aria-hidden="true"
        >
          <path d="M3 7h4m5 0h9M3 17h9m5 0h4" />
          <circle cx="9.5" cy="7" r="2.5" />
          <circle cx="14.5" cy="17" r="2.5" />
        </svg>
        <span>{triggerLabel}</span>
        {value.queryRewriteEnabled ? <span className="qa-rewrite-dot" /> : null}
        <svg
          width="12"
          height="12"
          viewBox="0 0 12 12"
          fill="none"
          stroke="currentColor"
          strokeWidth="1.5"
          aria-hidden="true"
        >
          <path d="m2 4 4 4 4-4" />
        </svg>
      </button>
      <GenerationOptionsPanel {...props} id={id} open={open} />
    </div>
  );
}

function GenerationOptionsPanel({
  id,
  open,
  value,
  capabilities,
  disabled = false,
  onChange,
}: QaGenerationOptionsControlProps & { id: string; open: boolean }) {
  const levels = supportedThinkingLevels(capabilities);
  const level = value.thinkingLevel;
  const current = level === null ? null : thinkingScaleLabel(level);
  const rewrite = capabilities?.queryRewriteEnabledSupported;
  const adjustable = levels.length > 0 || rewrite;
  const reset = normalizeOptionsForCapabilities(defaultGenerationOptionsDraft(), capabilities);
  const changed = level !== reset.thinkingLevel || value.queryRewriteEnabled;

  return (
    <div
      className="qa-generation-options"
      hidden={!open}
      id={id}
      role="group"
      aria-label="生成选项"
    >
      <div className="qa-option-heading">
        {rewrite ? (
          <div className="qa-rewrite">
            <button
              type="button"
              role="switch"
              className="qa-icon-button"
              aria-label="查询改写"
              aria-checked={value.queryRewriteEnabled}
              aria-describedby={id + "-rewrite"}
              disabled={disabled}
              onClick={() =>
                onChange({ ...value, queryRewriteEnabled: !value.queryRewriteEnabled })
              }
            >
              <QueryRewriteIcon />
            </button>
            <span role="tooltip" id={id + "-rewrite"} className="qa-tool-hint">
              查询改写已{value.queryRewriteEnabled ? "开启" : "关闭"}
              。改写或拆分问题会额外消耗额度，可能增加等待时间。
            </span>
          </div>
        ) : null}
        <strong>
          {levels.length ? "思考强度" : "生成选项"}
          {current ? (
            <>
              {" · "}
              <span>{current}</span>
            </>
          ) : null}
        </strong>
        {adjustable ? (
          <div className="qa-options-reset">
            <button
              type="button"
              className="qa-icon-button"
              aria-label="恢复默认设置"
              aria-disabled={!changed}
              disabled={disabled}
              onClick={() => changed && onChange(reset)}
            >
              <RefreshIcon />
            </button>
            <span role="tooltip" className="qa-tool-hint">
              恢复默认设置
            </span>
          </div>
        ) : null}
      </div>
      {levels.length ? (
        <QaThinkingScale
          levels={levels}
          value={level}
          disabled={disabled}
          onChange={(thinkingLevel) => onChange({ ...value, thinkingLevel })}
        />
      ) : (
        <p>{capabilities ? "当前模型不支持调整思考强度。" : "暂时无法读取生成选项。"}</p>
      )}
    </div>
  );
}
