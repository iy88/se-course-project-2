import type { ReasoningMessagePartProps, TextMessagePartProps } from "@assistant-ui/react";
import { useState } from "react";
import { ChevronRightIcon } from "./icons";
import { QaMarkdown } from "./markdown";
import { useQaMessageView, useThreadQaMessage, type QaMessageViewValue } from "./QaMessageContext";
import { partKindLabel } from "./stream";
import type { QaAssistantMessage, QaCitationView } from "./types";

function citationPositions(citations: readonly QaCitationView[]): Map<string, number> {
  const positions = new Map<string, number>();
  citations.forEach((citation, index) => {
    if (!positions.has(citation.citationId)) positions.set(citation.citationId, index + 1);
  });
  return positions;
}

function answerCitations(view: QaMessageViewValue, answerVersionId: string): QaCitationView[] {
  return view.citations.filter((citation) => citation.answerVersionId === answerVersionId);
}

export function QaTextPart({ id, text }: TextMessagePartProps) {
  const view = useQaMessageView();
  const message = useThreadQaMessage();
  if (!view || !message || message.role !== "ASSISTANT") return null;
  const part = message.parts.find((candidate) => candidate.partId === id);
  const kind = part?.kind ?? "GENERAL";
  const citationIds = part?.citationIds ?? [];
  const positions = citationPositions(answerCitations(view, message.messageId));
  const CitationMark = view.CitationMark;
  return (
    <div className={`qa-answer-part qa-part-${kind.toLowerCase()}`} data-part-id={part?.partId}>
      {kind === "MATERIAL" || kind === "NOTICE" ? (
        <span className="qa-part-tag">{partKindLabel(kind)}</span>
      ) : null}
      <QaMarkdown markdown={text} />
      {citationIds.length > 0 ? (
        <div className="qa-citation-marks" aria-label="引用">
          {citationIds.map((citationId, index) => (
            <span
              key={`${citationId}-${index}`}
              className="qa-citation-mark-wrap"
              data-active={view.selectedCitationId === citationId ? "true" : undefined}
            >
              <CitationMark
                citationId={citationId}
                label={String(positions.get(citationId) ?? index + 1)}
                onSelect={(selected) => view.onCitationSelect?.(selected, message.messageId)}
              />
            </span>
          ))}
        </div>
      ) : null}
    </div>
  );
}

function messageHasBody(message: QaAssistantMessage): boolean {
  return message.parts.some(
    (part) => part.kind !== "REASONING_SUMMARY" && part.markdown.trim() !== "",
  );
}

export function QaReasoningPart({ id, text }: ReasoningMessagePartProps) {
  const message = useThreadQaMessage();
  const [expanded, setExpanded] = useState(false);
  if (!message || message.role !== "ASSISTANT") return null;
  const hasBody = messageHasBody(message);
  const showContent = !hasBody || expanded;
  return (
    <section className="qa-reasoning" data-part-id={id}>
      {hasBody ? (
        <button
          type="button"
          className="qa-reasoning-toggle"
          aria-expanded={showContent}
          aria-label={showContent ? "收起思考摘要" : "展开思考摘要"}
          title={showContent ? "收起思考摘要" : "展开思考摘要"}
          onClick={() => setExpanded((value) => !value)}
        >
          <ChevronRightIcon />
          <span>思考摘要</span>
        </button>
      ) : (
        <div className="qa-reasoning-head">
          <span>思考摘要</span>
          <span className="qa-reasoning-live">思考中…</span>
        </div>
      )}
      {showContent ? (
        <div className="qa-reasoning-body">
          <QaMarkdown markdown={text} />
        </div>
      ) : null}
    </section>
  );
}
