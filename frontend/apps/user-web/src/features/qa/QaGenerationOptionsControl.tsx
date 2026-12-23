import { useEffect, useId, useRef, useState } from "react";
import {
  defaultGenerationOptionsDraft,
  supportedThinkingLevels,
  thinkingLevelLabel,
  type QaGenerationOptionsControlProps,
  type QaThinkingLevel,
} from "@project2/api-client";
import { QueryRewriteIcon, RefreshIcon } from "./icons";
import "./qa-generation-options.css";

function levelLabel(level: QaThinkingLevel | null) {
  if (level === null) return "默认";
  return level === "OFF" ? "关闭" : thinkingLevelLabel(level);
}

export function QaGenerationOptionsControl({
  value,
  capabilities,
  disabled = false,
  onChange,
}: QaGenerationOptionsControlProps) {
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
  const levels = [null, ...supportedThinkingLevels(capabilities)];
  const selected = Math.max(0, levels.indexOf(value.thinkingLevel));
  const level = levels[selected] ?? null;
  const current = levelLabel(level);
  const rewrite = capabilities?.queryRewriteEnabledSupported;
  const adjustable = levels.length > 1 || rewrite;
  const changed = selected !== 0 || value.queryRewriteEnabled;

  return (
    <div className="qa-options" ref={root}>
      <button
        type="button"
        className="qa-option-toggle"
        aria-label={`生成选项，思考强度${current}${value.queryRewriteEnabled ? "，查询改写已开启" : ""}`}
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
        <span>{selected === 0 ? "默认" : level === "OFF" ? "关闭思考" : `思考 · ${current}`}</span>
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
            思考强度 · <span>{current}</span>
          </strong>
          {adjustable ? (
            <button
              type="button"
              className="qa-icon-button"
              title="恢复默认设置"
              aria-label="恢复默认设置"
              disabled={disabled || !changed}
              onClick={() => onChange(defaultGenerationOptionsDraft())}
            >
              <RefreshIcon />
            </button>
          ) : null}
        </div>
        {levels.length > 1 ? (
          <div className="qa-thinking-scale">
            <div className="qa-thinking-track">
              <span style={{ width: `${(selected / (levels.length - 1)) * 100}%` }} />
              {levels.map((step) => (
                <i key={step ?? "default"} />
              ))}
            </div>
            <input
              type="range"
              min={0}
              max={levels.length - 1}
              step={1}
              value={selected}
              aria-label="思考强度"
              aria-valuetext={current}
              disabled={disabled}
              onChange={(event) =>
                onChange({ ...value, thinkingLevel: levels[event.target.valueAsNumber] ?? null })
              }
            />
            <div className="qa-scale-labels">
              {levels.map((level, index) => (
                <button
                  key={level ?? "default"}
                  type="button"
                  disabled={disabled}
                  tabIndex={-1}
                  aria-pressed={index === selected}
                  onClick={() => onChange({ ...value, thinkingLevel: level })}
                >
                  {levelLabel(level)}
                </button>
              ))}
            </div>
          </div>
        ) : null}
        {!adjustable ? (
          <p>
            {capabilities ? "当前模型仅支持默认设置。" : "暂时无法读取模型选项，将使用默认设置。"}
          </p>
        ) : null}
      </div>
    </div>
  );
}
