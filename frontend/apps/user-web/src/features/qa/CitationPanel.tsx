import { useMemo } from "react";
import {
  formatQaLocatorUnitRef,
  type CitationPanelProps,
  type QaCitationView,
} from "@project2/api-client";
import { CitationDetail } from "./CitationDetail";
import {
  citationAvailabilityLabel,
  citationDisplayFile,
  citationDisplayTitle,
} from "./citation-labels";
import "./qa-citations.css";

/**
 * QA-08 historical citation list and exact open action. Each explicit click assigns a fresh
 * visitId before the browser follows Location, while retries of that navigation reuse it.
 */
export function CitationPanel({
  sessionId,
  answerVersionId,
  citations,
  selectedCitationId,
  onSelect,
  onClose,
  onFeedback,
  onRetry,
}: CitationPanelProps) {
  const selected = useMemo(
    () =>
      citations.find((citation) => citation.citationId === selectedCitationId) ??
      citations[0] ??
      null,
    [citations, selectedCitationId],
  );
  const ordinal = selected ? citationOrdinal(citations, selected) : 1;

  return (
    <aside className="qa-citation-panel" aria-label="引用来源">
      <header className="qa-citation-panel-header">
        <div>
          <p className="qa-citation-panel-eyebrow">引用资料</p>
          <h2 className="qa-citation-panel-title">回答依据</h2>
        </div>
        <button
          type="button"
          className="qa-citation-close"
          aria-label="关闭引用面板"
          onClick={onClose}
        >
          ×
        </button>
      </header>
      <div className="qa-citation-panel-body">
        <CitationList citations={citations} selectedId={selected?.citationId} onSelect={onSelect} />
        {selected ? (
          <CitationDetail
            key={selected.citationId}
            citation={selected}
            ordinal={ordinal}
            sessionId={sessionId}
            answerVersionId={answerVersionId}
            onFeedback={onFeedback}
            onRetry={onRetry}
          />
        ) : null}
      </div>
    </aside>
  );
}

function CitationList({
  citations,
  selectedId,
  onSelect,
}: {
  citations: QaCitationView[];
  selectedId: string | undefined;
  onSelect: (citationId: string) => void;
}) {
  if (citations.length === 0) {
    return (
      <nav className="qa-citation-list" aria-label="引用列表">
        <p className="muted">该回答暂无引用资料。</p>
      </nav>
    );
  }
  return (
    <nav className="qa-citation-list" aria-label="引用列表">
      {citations.map((citation, index) => {
        const active = citation.citationId === selectedId;
        const unitRef = citation.locators[0]?.unitRef;
        return (
          <button
            key={citation.citationId}
            type="button"
            className={`qa-citation-list-item${active ? " is-selected" : ""}`}
            aria-pressed={active}
            onClick={() => onSelect(citation.citationId)}
          >
            <span className="qa-citation-ordinal">[{citation.ordinal ?? index + 1}]</span>
            <span className="qa-citation-list-text">
              <span className="qa-citation-list-title">{citationDisplayTitle(citation)}</span>
              <span className="qa-citation-list-meta">
                {unitRef && <>{formatQaLocatorUnitRef(unitRef)} · </>}
                {citationDisplayFile(citation)} · {citationAvailabilityLabel(citation.availability)}
              </span>
            </span>
          </button>
        );
      })}
    </nav>
  );
}

function citationOrdinal(citations: QaCitationView[], selected: QaCitationView): number {
  const index = citations.indexOf(selected);
  return selected.ordinal ?? (index >= 0 ? index + 1 : 1);
}
