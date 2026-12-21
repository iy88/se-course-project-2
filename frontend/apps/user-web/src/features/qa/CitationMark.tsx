import type { CitationMarkProps } from "@project2/api-client";
import "./qa-citations.css";

/** Inline reference marker rendered next to an answer segment. */
export function CitationMark({ citationId, onSelect, label }: CitationMarkProps) {
  const text = label ?? "#";
  return (
    <button
      type="button"
      className="qa-citation-mark"
      aria-label={`查看引用 ${text}`}
      data-citation-id={citationId}
      onClick={() => onSelect(citationId)}
    >
      [{text}]
    </button>
  );
}
