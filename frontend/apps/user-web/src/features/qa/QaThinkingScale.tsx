import { useRef, useState, type KeyboardEvent, type PointerEvent } from "react";
import { thinkingLevelLabel, type QaThinkingLevel } from "@project2/api-client";

export function thinkingScaleLabel(level: QaThinkingLevel): string {
  return level === "OFF" ? "关闭" : thinkingLevelLabel(level);
}

type QaThinkingScaleProps = {
  levels: QaThinkingLevel[];
  value: QaThinkingLevel | null;
  disabled: boolean;
  onChange: (value: QaThinkingLevel) => void;
};

export function QaThinkingScale({ levels, value, disabled, onChange }: QaThinkingScaleProps) {
  const track = useRef<HTMLDivElement>(null);
  const [dragPosition, setDragPosition] = useState<number | null>(null);
  const last = levels.length - 1;
  const selected = value === null ? -1 : levels.indexOf(value);
  const position = dragPosition ?? Math.max(selected, 0) / Math.max(last, 1);
  const visualSelection = dragPosition === null ? selected : Math.round(position * last);

  function choose(index: number) {
    const level = levels[index];
    if (level) onChange(level);
  }

  function pointerPosition(event: PointerEvent<HTMLInputElement>): number {
    const bounds = track.current?.getBoundingClientRect();
    return bounds?.width
      ? Math.min(1, Math.max(0, (event.clientX - bounds.left) / bounds.width))
      : 0;
  }

  function startDrag(event: PointerEvent<HTMLInputElement>) {
    if (event.button !== 0 || !event.isPrimary || disabled) return;
    event.preventDefault();
    event.currentTarget.focus({ preventScroll: true });
    event.currentTarget.setPointerCapture(event.pointerId);
    setDragPosition(pointerPosition(event));
  }

  function moveDrag(event: PointerEvent<HTMLInputElement>) {
    if (event.currentTarget.hasPointerCapture(event.pointerId)) {
      setDragPosition(pointerPosition(event));
    }
  }

  function finishDrag(event: PointerEvent<HTMLInputElement>) {
    if (!event.currentTarget.hasPointerCapture(event.pointerId)) return;
    choose(Math.round(pointerPosition(event) * last));
    setDragPosition(null);
  }

  function selectFirst(event: KeyboardEvent<HTMLInputElement>) {
    if (selected < 0 && ["Home", "ArrowLeft", "ArrowDown", " ", "Enter"].includes(event.key)) {
      event.preventDefault();
      choose(0);
    }
  }

  return (
    <div className="qa-thinking-scale" data-dragging={dragPosition !== null}>
      {last > 0 ? (
        <>
          <div className="qa-thinking-track" ref={track} aria-hidden="true">
            <span className="qa-thinking-fill" style={{ width: `${position * 100}%` }} />
            {levels.map((level, index) => (
              <i key={level} data-filled={index / last < position} />
            ))}
            {visualSelection >= 0 ? (
              <span className="qa-thinking-thumb" style={{ left: `${position * 100}%` }} />
            ) : null}
          </div>
          <input
            type="range"
            min={0}
            max={last}
            value={Math.max(visualSelection, 0)}
            aria-label="思考强度"
            aria-valuetext={
              visualSelection >= 0 ? thinkingScaleLabel(levels[visualSelection]) : "未选择"
            }
            disabled={disabled}
            onChange={(event) => choose(event.currentTarget.valueAsNumber)}
            onKeyDown={selectFirst}
            onPointerDown={startDrag}
            onPointerMove={moveDrag}
            onPointerUp={finishDrag}
            onLostPointerCapture={() => setDragPosition(null)}
          />
        </>
      ) : null}
      <div className="qa-scale-labels">
        {levels.map((level, index) => (
          <button
            key={level}
            type="button"
            disabled={disabled}
            tabIndex={last > 0 ? -1 : undefined}
            aria-pressed={index === visualSelection}
            onClick={() => choose(index)}
          >
            {thinkingScaleLabel(level)}
          </button>
        ))}
      </div>
    </div>
  );
}
