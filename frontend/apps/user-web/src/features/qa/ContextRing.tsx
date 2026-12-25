import { useEffect, useId, useRef, useState, type RefObject } from "react";
import type { QaContextUsage } from "./types";

function compactTokens(value: number): string {
  if (value >= 1_000_000 && value % 1_000_000 === 0) return `${value / 1_000_000}M`;
  if (value >= 1000 && value % 1000 === 0) return `${value / 1000}K`;
  return String(value);
}

function percentLabel(value: number): string {
  if (value > 0 && value < 1) return "<1%";
  if (value > 99 && value < 100) return ">99%";
  return `${Math.round(value)}%`;
}

type RingModel = {
  used: number | null;
  limit: number | null;
  percent: number | null;
  tone: "neutral" | "warn" | "danger" | "unknown";
  ariaLabel: string;
};

function ringModel(usage: QaContextUsage | null | undefined): RingModel {
  const limit = usage?.contextLimitTokens ?? null;
  const used = usage?.usedInputTokens ?? null;
  const known =
    usage !== null &&
    usage !== undefined &&
    usage.countKind === "EXACT" &&
    typeof used === "number" &&
    Number.isSafeInteger(used) &&
    typeof limit === "number" &&
    Number.isSafeInteger(limit) &&
    limit > 0 &&
    used > 0 &&
    used <= limit;
  if (!known) {
    return {
      used: null,
      limit: null,
      percent: null,
      tone: "unknown",
      ariaLabel: "上下文用量缺失",
    };
  }
  const raw = (used / limit) * 100;
  const percent = raw >= 1 && raw <= 99 ? Math.round(raw) : raw;
  const tone = percent >= 100 ? "danger" : percent >= 90 ? "warn" : "neutral";
  return {
    used,
    limit,
    percent,
    tone,
    ariaLabel: `上下文用量 ${percentLabel(percent)}，已用 ${compactTokens(used)} / ${compactTokens(limit)} tokens`,
  };
}

function RingTooltip({ model, id, open }: { model: RingModel; id: string; open: boolean }) {
  if (model.percent === null || model.used === null || model.limit === null) {
    return (
      <div id={id} role="tooltip" className={`qa-context-tooltip${open ? " is-open" : ""}`}>
        <p>上下文窗口</p>
        <p>用量缺失</p>
      </div>
    );
  }
  return (
    <div id={id} role="tooltip" className={`qa-context-tooltip${open ? " is-open" : ""}`}>
      <p>上下文窗口</p>
      <p>
        已用 {percentLabel(model.percent)}（剩余 {percentLabel(100 - model.percent)}）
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

export function ContextRing({ usage }: { usage: QaContextUsage | null | undefined }) {
  const tooltipId = useId();
  const [open, setOpen] = useState(false);
  const container = useRef<HTMLDivElement>(null);
  useDismissOnOutside(open, setOpen, container);
  const model = ringModel(usage);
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
