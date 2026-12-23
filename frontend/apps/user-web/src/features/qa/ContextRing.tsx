import { useEffect, useId, useRef, useState, type RefObject } from "react";
import type { QaThinkingLevel } from "@project2/api-client";
import type { QaContextUsage } from "./types";

function compactTokens(value: number): string {
  if (!Number.isFinite(value) || value < 0) return "未知";
  if (value >= 1_000_000) return `${(value / 1_000_000).toFixed(1)}m`;
  if (value >= 1000) {
    const thousands = value / 1000;
    return `${Number.isInteger(thousands) ? thousands : thousands.toFixed(1)}k`;
  }
  return String(Math.round(value));
}

export function effectiveInputLimit(
  usage: QaContextUsage,
  thinkingLevel: QaThinkingLevel | null = null,
): number | null {
  if (thinkingLevel === "OFF" && typeof usage.nonThinkingInputLimitTokens === "number") {
    return usage.nonThinkingInputLimitTokens;
  }
  if (typeof usage.effectiveInputLimitTokens === "number") return usage.effectiveInputLimitTokens;
  if (typeof usage.contextLimitTokens !== "number") return null;
  return typeof usage.maxOutputTokens === "number"
    ? Math.max(0, usage.contextLimitTokens - usage.maxOutputTokens)
    : usage.contextLimitTokens;
}

type RingModel = {
  used: number | null;
  limit: number | null;
  percent: number | null;
  tone: "neutral" | "warn" | "danger" | "unknown";
  ariaLabel: string;
};

function ringModel(
  usage: QaContextUsage | null | undefined,
  thinkingLevel: QaThinkingLevel | null,
): RingModel {
  const limit = usage ? effectiveInputLimit(usage, thinkingLevel) : null;
  const used = usage?.usedInputTokens ?? null;
  const known =
    usage !== null &&
    usage !== undefined &&
    usage.countKind !== "UNAVAILABLE" &&
    typeof used === "number" &&
    typeof limit === "number" &&
    limit > 0;
  if (!known) {
    return {
      used: null,
      limit: null,
      percent: null,
      tone: "unknown",
      ariaLabel: "上下文用量未能计量",
    };
  }
  const percent = Math.max(0, Math.min(100, (used / limit) * 100));
  const rounded = Math.round(percent);
  const tone = rounded >= 100 ? "danger" : rounded >= 90 ? "warn" : "neutral";
  return {
    used,
    limit,
    percent,
    tone,
    ariaLabel: `上下文用量 ${rounded}%，已用 ${compactTokens(used)} / ${compactTokens(limit)} tokens`,
  };
}

function RingTooltip({ model, id, open }: { model: RingModel; id: string; open: boolean }) {
  if (model.percent === null || model.used === null || model.limit === null) {
    return (
      <div id={id} role="tooltip" className={`qa-context-tooltip${open ? " is-open" : ""}`}>
        <p>上下文窗口</p>
        <p>未能计量</p>
        <p>—</p>
      </div>
    );
  }
  const rounded = Math.round(model.percent);
  return (
    <div id={id} role="tooltip" className={`qa-context-tooltip${open ? " is-open" : ""}`}>
      <p>上下文窗口</p>
      <p>
        已用 {rounded}%（剩余 {Math.max(0, 100 - rounded)}%）
      </p>
      <p>
        {compactTokens(model.used)} / {compactTokens(model.limit)} tokens
      </p>
    </div>
  );
}

function useDismissOnOutside(
  open: boolean,
  setOpen: (value: boolean) => void,
  container: RefObject<HTMLDivElement | null>,
) {
  useEffect(() => {
    if (!open) return;
    const onPointerDown = (event: PointerEvent) => {
      if (container.current && !container.current.contains(event.target as Node)) setOpen(false);
    };
    const onKeyDown = (event: KeyboardEvent) => {
      if (event.key === "Escape") setOpen(false);
    };
    document.addEventListener("pointerdown", onPointerDown);
    document.addEventListener("keydown", onKeyDown);
    return () => {
      document.removeEventListener("pointerdown", onPointerDown);
      document.removeEventListener("keydown", onKeyDown);
    };
  }, [open, setOpen, container]);
}

export function ContextRing({
  usage,
  thinkingLevel,
}: {
  usage: QaContextUsage | null | undefined;
  thinkingLevel: QaThinkingLevel | null;
}) {
  const tooltipId = useId();
  const [open, setOpen] = useState(false);
  const container = useRef<HTMLDivElement>(null);
  useDismissOnOutside(open, setOpen, container);
  const model = ringModel(usage, thinkingLevel);
  const radius = 9;
  const circumference = 2 * Math.PI * radius;
  const dashOffset =
    model.percent === null ? circumference : circumference * (1 - model.percent / 100);
  return (
    <div className="qa-context-ring-wrap" ref={container}>
      <button
        type="button"
        className={`qa-context-ring qa-context-${model.tone}`}
        aria-label={model.ariaLabel}
        aria-describedby={open ? tooltipId : undefined}
        aria-expanded={open}
        onFocus={(event) => {
          if (event.currentTarget.matches(":focus-visible")) setOpen(true);
        }}
        onBlur={() => setOpen(false)}
        onClick={() => setOpen((value) => !value)}
      >
        <svg viewBox="0 0 24 24" width="24" height="24" aria-hidden="true">
          <circle className="qa-context-ring-track" cx="12" cy="12" r={radius} />
          {model.percent !== null ? (
            <circle
              className="qa-context-ring-fill"
              cx="12"
              cy="12"
              r={radius}
              strokeDasharray={circumference}
              strokeDashoffset={dashOffset}
              transform="rotate(-90 12 12)"
            />
          ) : null}
        </svg>
      </button>
      <RingTooltip model={model} id={tooltipId} open={open} />
    </div>
  );
}
