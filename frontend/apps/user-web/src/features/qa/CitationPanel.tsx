import { useEffect, useMemo, useState } from "react";
import type { CitationPanelProps, QaCitationView } from "@project2/api-client";
import { qaCitationOpenHref } from "@project2/api-client";
import "./qa-citations.css";

function availabilityText(availability: QaCitationView["availability"]): string {
  if (availability === "AVAILABLE") return "可打开";
  if (availability === "UNAVAILABLE") return "已不可打开";
  return "暂时无法确认";
}

function citationTitle(citation: QaCitationView): string {
  return citation.titleSnapshot?.trim() || "未命名资料";
}

function citationFile(citation: QaCitationView): string {
  return citation.fileNameSnapshot?.trim() || "文件未知";
}

function locatorText(citation: QaCitationView): string {
  const first = citation.locators[0];
  if (!first) return "未记录定位信息";
  const range =
    first.start !== null &&
    first.start !== undefined &&
    first.end !== null &&
    first.end !== undefined
      ? `（第 ${first.start}–${first.end} 字）`
      : "";
  const extra = citation.locators.length > 1 ? ` 等 ${citation.locators.length} 处` : "";
  return `${first.unitRef}${range}${extra}`;
}

/**
 * QA-08 historical citation list and exact open action. A visit id stays stable for one citation
 * selection so retries reuse the same access fact; a different citation gets a new visit id.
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
  const [visitByCitation, setVisitByCitation] = useState<Record<string, string>>({});

  useEffect(() => {
    if (!selected) return;
    setVisitByCitation((current) =>
      current[selected.citationId]
        ? current
        : { ...current, [selected.citationId]: crypto.randomUUID() },
    );
  }, [selected]);

  const visitId = selected ? visitByCitation[selected.citationId] : undefined;
  const openHref =
    selected && selected.availability === "AVAILABLE" && sessionId && visitId !== undefined
      ? qaCitationOpenHref(
          {
            sessionId,
            answerVersionId,
            citationId: selected.citationId,
          },
          visitId,
        )
      : undefined;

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
        <nav className="qa-citation-list" aria-label="引用列表">
          {citations.length === 0 ? (
            <p className="muted">该回答暂无引用资料。</p>
          ) : (
            citations.map((citation, index) => {
              const ordinal = citation.ordinal ?? index + 1;
              const active = citation.citationId === selected?.citationId;
              return (
                <button
                  key={citation.citationId}
                  type="button"
                  className={`qa-citation-list-item${active ? " is-selected" : ""}`}
                  aria-pressed={active}
                  onClick={() => onSelect(citation.citationId)}
                >
                  <span className="qa-citation-ordinal">[{ordinal}]</span>
                  <span className="qa-citation-list-text">
                    <span className="qa-citation-list-title">{citationTitle(citation)}</span>
                    <span className="qa-citation-list-meta">
                      {citationFile(citation)} · {availabilityText(citation.availability)}
                    </span>
                  </span>
                </button>
              );
            })
          )}
        </nav>

        {selected ? (
          <section className="qa-citation-detail" aria-label="引用详情">
            <div className="qa-citation-detail-heading">
              <span className="qa-citation-badge">
                [{selected.ordinal ?? citations.indexOf(selected) + 1}]
              </span>
              <h3>{citationTitle(selected)}</h3>
            </div>
            <dl className="qa-citation-fields">
              {selected.courseTitleSnapshot ? (
                <div>
                  <dt>课程</dt>
                  <dd>{selected.courseTitleSnapshot}</dd>
                </div>
              ) : null}
              <div>
                <dt>文件</dt>
                <dd>{citationFile(selected)}</dd>
              </div>
              <div>
                <dt>定位</dt>
                <dd>{locatorText(selected)}</dd>
              </div>
              <div>
                <dt>状态</dt>
                <dd
                  className={`qa-citation-availability is-${selected.availability.toLowerCase()}`}
                >
                  {availabilityText(selected.availability)}
                </dd>
              </div>
            </dl>
            <p className="qa-citation-note">
              {selected.availability === "AVAILABLE"
                ? "将按当前账号重新校验资料资格并打开该版本；资料被撤下或替换后会拒绝打开。"
                : selected.availability === "UNAVAILABLE"
                  ? "资料当前已不可打开，回答与引用记录仍然保留。"
                  : "暂时无法确认资料是否可打开，可稍后重试。"}
            </p>
            <div className="qa-citation-actions">
              {openHref ? (
                <a
                  href={openHref}
                  target="_blank"
                  rel="noopener noreferrer"
                  className="button button-sm qa-citation-open"
                >
                  打开资料
                </a>
              ) : selected.availability === "UNKNOWN" && onRetry ? (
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
                  onClick={() => onFeedback(selected)}
                >
                  反馈引用
                </button>
              ) : null}
            </div>
          </section>
        ) : null}
      </div>
    </aside>
  );
}
