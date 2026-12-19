import { useEffect, useId, useMemo, useState } from "react";
import { qaApi } from "../../../src/features/qa/api";
import type {
  CitationMarkProps,
  CitationPanelProps,
} from "../../../src/features/qa/component-types";
import type { QaCitationView } from "../../../src/features/qa/types";

export function DefaultCitationMark({ citationId, onSelect, label }: CitationMarkProps) {
  return (
    <button
      type="button"
      className="qa-citation-mark"
      aria-label={`查看引用 ${label ?? citationId}`}
      title={`查看引用 ${label ?? citationId}`}
      onClick={() => onSelect(citationId)}
    >
      [{label ?? "#"}]
    </button>
  );
}

function citationLocation(citation: QaCitationView): string {
  const locators = citation.locators.filter((locator) => locator.unitRef);
  if (locators.length === 0) return "位置未标注";
  const first = locators[0]!;
  const range =
    first.start !== null && first.start !== undefined
      ? `${first.start}${first.end !== null && first.end !== undefined ? `–${first.end}` : ""}`
      : "";
  return `${first.unitRef}${range}${locators.length > 1 ? ` 等 ${locators.length} 处` : ""}`;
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
  return (
    <ul className="qa-citation-list">
      {citations.map((citation, index) => (
        <li key={citation.citationId}>
          <button
            type="button"
            className={`qa-citation-item${citation.citationId === selectedId ? " is-selected" : ""}`}
            onClick={() => onSelect(citation.citationId)}
          >
            <span className="qa-citation-index">{index + 1}</span>
            <span>
              <strong>{citation.titleSnapshot || "未命名资料"}</strong>
              <span className="muted">
                {citation.fileNameSnapshot || "文件未知"} · {citationLocation(citation)}
              </span>
            </span>
          </button>
        </li>
      ))}
    </ul>
  );
}

function CitationDetail({
  citation,
  sessionId,
  answerVersionId,
  visitId,
  onFeedback,
  onRetry,
}: {
  citation: QaCitationView | undefined;
  sessionId: string | null;
  answerVersionId: string;
  visitId: string | undefined;
  onFeedback?: (citation: QaCitationView) => void;
  onRetry?: () => void;
}) {
  if (!citation) return null;
  const status =
    citation.availability === "AVAILABLE"
      ? "可打开"
      : citation.availability === "UNAVAILABLE"
        ? "资料已失效"
        : "暂时无法确认";
  return (
    <section className="qa-citation-detail" aria-label="引用详情">
      <h3>{citation.titleSnapshot || "未命名资料"}</h3>
      <p className="muted">
        {citation.courseTitleSnapshot ? `${citation.courseTitleSnapshot} · ` : ""}
        {citation.fileNameSnapshot || "文件未知"}
      </p>
      <p className="muted">{citationLocation(citation)}</p>
      <p className="qa-citation-status">状态：{status}</p>
      <div className="qa-citation-actions">
        {citation.availability === "AVAILABLE" && sessionId ? (
          <a
            className="button button-sm"
            href={qaApi.citationOpenHref(
              sessionId,
              citation.answerVersionId || answerVersionId,
              citation.citationId,
              visitId ?? crypto.randomUUID(),
            )}
            target="_blank"
            rel="noopener noreferrer"
          >
            打开资料
          </a>
        ) : null}
        {citation.availability === "UNKNOWN" && onRetry ? (
          <button type="button" className="button button-secondary button-sm" onClick={onRetry}>
            重试
          </button>
        ) : null}
        {onFeedback ? (
          <button
            type="button"
            className="button button-secondary button-sm"
            onClick={() => onFeedback(citation)}
          >
            反馈引用
          </button>
        ) : null}
      </div>
    </section>
  );
}

function useVisitIds(citations: QaCitationView[], selectedCitationId: string | null) {
  const [visits, setVisits] = useState<Record<string, string>>({});
  useEffect(() => {
    if (!selectedCitationId || visits[selectedCitationId]) return;
    if (!citations.some((citation) => citation.citationId === selectedCitationId)) return;
    setVisits((current) =>
      current[selectedCitationId]
        ? current
        : { ...current, [selectedCitationId]: crypto.randomUUID() },
    );
  }, [citations, selectedCitationId, visits]);
  return visits;
}

export function DefaultCitationPanel({
  sessionId,
  answerVersionId,
  citations,
  selectedCitationId,
  onSelect,
  onClose,
  onFeedback,
  onRetry,
}: CitationPanelProps) {
  const titleId = useId();
  const visits = useVisitIds(citations, selectedCitationId);
  const selected = useMemo(
    () =>
      citations.find((citation) => citation.citationId === selectedCitationId) ??
      citations[0] ??
      undefined,
    [citations, selectedCitationId],
  );
  return (
    <aside className="qa-citation-panel" aria-labelledby={titleId}>
      <header className="qa-panel-header">
        <h2 id={titleId}>引用来源</h2>
        <button type="button" className="button button-secondary button-sm" onClick={onClose}>
          关闭
        </button>
      </header>
      {citations.length === 0 ? (
        <p className="muted">本条回答没有引用资料。</p>
      ) : (
        <>
          <CitationList
            citations={citations}
            selectedId={selected?.citationId}
            onSelect={onSelect}
          />
          <CitationDetail
            citation={selected}
            sessionId={sessionId}
            answerVersionId={answerVersionId}
            visitId={selected ? visits[selected.citationId] : undefined}
            onFeedback={onFeedback}
            onRetry={onRetry}
          />
        </>
      )}
    </aside>
  );
}
