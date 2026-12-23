import { Fragment, type ReactNode } from "react";
import { citationLine } from "./qa-markdown-patterns";
import type { QaMarkdownCitation } from "./qa-markdown-types";

export type CitationRenderOptions = {
  citations: ReadonlyMap<number, QaMarkdownCitation>;
  renderCitation?: (citation: QaMarkdownCitation, label: string) => ReactNode;
  allowCitations: boolean;
  markerLines: ReadonlySet<number>;
};

export type CitationBlockResult = {
  node: ReactNode;
  nextIndex: number;
};

function parseCitationOrdinals(raw: string): number[] {
  const seen = new Set<number>();
  const ordinals: number[] = [];
  for (const part of raw.split(",")) {
    const ordinal = Number(part);
    if (Number.isSafeInteger(ordinal) && ordinal > 0 && !seen.has(ordinal)) {
      seen.add(ordinal);
      ordinals.push(ordinal);
    }
  }
  return ordinals;
}

function renderCitationOrdinal(
  ordinal: number,
  index: number,
  options: CitationRenderOptions,
): ReactNode {
  const citation = options.citations.get(ordinal);
  if (!citation) {
    return (
      <span key={`${ordinal}-${index}`} className="qa-citation-unmatched">
        [cite:{ordinal}]
      </span>
    );
  }
  const key = `${citation.citationId}-${index}`;
  if (options.renderCitation) {
    return <Fragment key={key}>{options.renderCitation(citation, String(ordinal))}</Fragment>;
  }
  return (
    <span key={key} className="qa-citation-literal">
      [cite:{ordinal}]
    </span>
  );
}

export function parseCitationBlock(
  line: string,
  index: number,
  options: CitationRenderOptions,
): CitationBlockResult | null {
  if (!options.allowCitations || !options.markerLines.has(index)) return null;
  const marker = citationLine.exec(line);
  if (!marker) return null;
  const ordinals = parseCitationOrdinals(marker[1] ?? "");
  return {
    node: (
      <div className="qa-citation-line" aria-label="引用">
        {ordinals.map((ordinal, ordinalIndex) =>
          renderCitationOrdinal(ordinal, ordinalIndex, options),
        )}
      </div>
    ),
    nextIndex: index + 1,
  };
}
