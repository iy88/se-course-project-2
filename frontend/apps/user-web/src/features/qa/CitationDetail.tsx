import { useState, type MouseEvent } from "react";
import {
  formatQaLocatorText,
  qaCitationOpenHref,
  type CitationPanelProps,
  type QaCitationView,
} from "@project2/api-client";
import {
  citationAvailabilityLabel,
  citationDisplayFile,
  citationDisplayTitle,
} from "./citation-labels";

type Props = {
  citation: QaCitationView;
  ordinal: number;
  sessionId: string | null;
  answerVersionId: string;
  onFeedback?: CitationPanelProps["onFeedback"];
  onRetry?: () => void;
};

export function CitationDetail({
  citation,
  ordinal,
  sessionId,
  answerVersionId,
  onFeedback,
  onRetry,
}: Props) {
  const [visitId, setVisitId] = useState(() => crypto.randomUUID());
  const canOpen = citation.availability === "AVAILABLE" && Boolean(sessionId);
  const openHref = canOpen
    ? qaCitationOpenHref(
        { sessionId: sessionId!, answerVersionId, citationId: citation.citationId },
        visitId,
      )
    : undefined;

  function refreshOpenHref(event: MouseEvent<HTMLAnchorElement>) {
    if (!sessionId) return;
    const next = crypto.randomUUID();
    setVisitId(next);
    event.currentTarget.href = qaCitationOpenHref(
      { sessionId, answerVersionId, citationId: citation.citationId },
      next,
    );
  }

  return (
    <section className="qa-citation-detail" aria-label="引用详情">
      <div className="qa-citation-detail-heading">
        <span className="qa-citation-badge">[{ordinal}]</span>
        <h3>{citationDisplayTitle(citation)}</h3>
      </div>
      <dl className="qa-citation-fields">
        {citation.courseTitleSnapshot ? (
          <div>
            <dt>课程</dt>
            <dd>{citation.courseTitleSnapshot}</dd>
          </div>
        ) : null}
        <div>
          <dt>文件</dt>
          <dd>{citationDisplayFile(citation)}</dd>
        </div>
        <div>
          <dt>定位</dt>
          <dd title={citation.locators[0]?.unitRef}>{formatQaLocatorText(citation.locators)}</dd>
        </div>
        <div>
          <dt>状态</dt>
          <dd className={`qa-citation-availability is-${citation.availability.toLowerCase()}`}>
            {citationAvailabilityLabel(citation.availability)}
          </dd>
        </div>
      </dl>
      <p className="qa-citation-note">{availabilityNote(citation.availability)}</p>
      <div className="qa-citation-actions">
        {openHref ? (
          <a
            href={openHref}
            target="_blank"
            rel="noopener noreferrer"
            className="button button-sm qa-citation-open"
            onClick={refreshOpenHref}
            onAuxClick={refreshOpenHref}
          >
            打开资料
          </a>
        ) : citation.availability === "UNKNOWN" && onRetry ? (
          <button type="button" className="button button-sm" onClick={onRetry}>
            重试检查
          </button>
        ) : (
          <button type="button" className="button button-sm" disabled>
            打开资料
          </button>
        )}
        {onFeedback ? (
          <button
            type="button"
            className="link-button qa-citation-feedback"
            onClick={() => onFeedback(citation)}
          >
            反馈引用
          </button>
        ) : null}
      </div>
    </section>
  );
}

function availabilityNote(availability: QaCitationView["availability"]): string {
  if (availability === "AVAILABLE") {
    return "将按当前账号重新校验资料资格并打开该版本；资料被撤下或替换后会拒绝打开。";
  }
  if (availability === "UNAVAILABLE") {
    return "资料当前已不可打开，回答与引用记录仍然保留。";
  }
  return "暂时无法确认资料是否可打开，可稍后重试。";
}
