import { useState } from "react";
import { DefaultCitationMark } from "./Citation";
import { QaMarkdown } from "./markdown";
import { BranchNavigation, FailureBox, PartView, QueryTokenUsageLine } from "./message-components";
import type { MessageRendererProps } from "./message-types";
import type { QaAssistantMessage, QaCitationView, QaPartView } from "./types";

function ReasoningSection({ parts, hasBody }: { parts: QaPartView[]; hasBody: boolean }) {
  const [expanded, setExpanded] = useState(false);
  if (parts.length === 0) return null;
  const showContent = !hasBody || expanded;
  return (
    <section className="qa-reasoning">
      {hasBody ? (
        <button
          type="button"
          className="qa-reasoning-toggle"
          aria-expanded={expanded}
          onClick={() => setExpanded((value) => !value)}
        >
          {expanded ? "收起思考摘要" : "展开思考摘要"}
        </button>
      ) : null}
      {showContent ? (
        <div className="qa-reasoning-body">
          {parts.map((part) => (
            <QaMarkdown key={part.partId} markdown={part.markdown} />
          ))}
        </div>
      ) : null}
    </section>
  );
}

function AssistantHeader({ message }: { message: QaAssistantMessage }) {
  const processing = message.status === "QUEUED" || message.status === "RUNNING";
  const label = processing ? "处理中…" : message.status === "COMPLETED" ? "已完成" : "生成失败";
  return (
    <div className="qa-assistant-header">
      <strong>课笺助手</strong>
      <span className={`qa-status-tag qa-status-${message.status.toLowerCase()}`}>{label}</span>
      {processing ? <span className="qa-processing-dot" aria-hidden="true" /> : null}
    </div>
  );
}

function AssistantActions({
  message,
  readOnly,
  archived,
  busy,
  onCopy,
  onRegenerate,
  onFeedback,
}: {
  message: QaAssistantMessage;
  readOnly?: boolean;
  archived?: boolean;
  busy?: boolean;
  onCopy?: (message: QaAssistantMessage) => void;
  onRegenerate?: (message: QaAssistantMessage) => void;
  onFeedback?: (targetType: "answer" | "citation", targetId: string) => void;
}) {
  const terminal = message.status === "COMPLETED" || message.status === "FAILED";
  if (readOnly) return null;
  return (
    <div className="qa-message-actions">
      {terminal ? (
        <button
          type="button"
          className="link-button"
          onClick={() => {
            if (onCopy) onCopy(message);
            else if (typeof navigator !== "undefined" && navigator.clipboard) {
              const text = message.parts.map((part) => part.markdown).join("\n\n");
              void navigator.clipboard.writeText(text);
            }
          }}
        >
          复制
        </button>
      ) : null}
      {terminal && !archived && onRegenerate ? (
        <button
          type="button"
          className="link-button"
          disabled={busy}
          onClick={() => onRegenerate(message)}
        >
          重新生成
        </button>
      ) : null}
      {terminal && !archived && onFeedback ? (
        <button
          type="button"
          className="link-button"
          disabled={busy}
          onClick={() => onFeedback("answer", message.messageId)}
        >
          反馈
        </button>
      ) : null}
    </div>
  );
}

function AssistantParts({
  bodyParts,
  citations,
  answerVersionId,
  onCitationSelect,
  CitationMark,
}: {
  bodyParts: QaPartView[];
  citations: readonly QaCitationView[];
  answerVersionId: string;
  onCitationSelect?: (citationId: string, answerVersionId: string) => void;
  CitationMark: NonNullable<NonNullable<MessageRendererProps["components"]>["CitationMark"]>;
}) {
  return (
    <div className="qa-answer-parts">
      {bodyParts.map((part) => (
        <PartView
          key={part.partId}
          part={part}
          citations={citations}
          answerVersionId={answerVersionId}
          onCitationSelect={onCitationSelect}
          CitationMark={CitationMark}
        />
      ))}
    </div>
  );
}

export function AssistantMessageRenderer({
  message,
  readOnly,
  busy,
  archived,
  siblings,
  answerNotice,
  citations,
  onCitationSelect,
  onRegenerate,
  onFeedback,
  onActivateAnswer,
  onCopy,
  components,
}: MessageRendererProps & { message: QaAssistantMessage }) {
  const CitationMark = components?.CitationMark ?? DefaultCitationMark;
  const reasoningParts = message.parts.filter(
    (part) => part.kind === "REASONING_SUMMARY" && part.markdown.trim() !== "",
  );
  const bodyParts = message.parts.filter((part) => part.kind !== "REASONING_SUMMARY");
  const answerCitations = citations.filter(
    (citation) => citation.answerVersionId === message.messageId,
  );
  const processing = message.status === "QUEUED" || message.status === "RUNNING";
  const hasBody = bodyParts.some((part) => part.markdown.trim() !== "");
  return (
    <article className="qa-message qa-message-assistant" data-message-id={message.messageId}>
      <div className="qa-assistant-card">
        <AssistantHeader message={message} />
        <ReasoningSection parts={reasoningParts} hasBody={hasBody} />
        <AssistantParts
          bodyParts={bodyParts}
          citations={answerCitations.length > 0 ? answerCitations : citations}
          answerVersionId={message.messageId}
          onCitationSelect={onCitationSelect}
          CitationMark={CitationMark}
        />
        {message.status === "FAILED" ? (
          <FailureBox
            message={message}
            notice={answerNotice}
            readOnly={readOnly}
            archived={archived}
            busy={busy}
            onRegenerate={onRegenerate}
          />
        ) : null}
        {!processing && message.queryTokenUsage ? (
          <QueryTokenUsageLine usage={message.queryTokenUsage} />
        ) : null}
        <div className="qa-message-meta">
          <time dateTime={message.createdAt}>
            {new Date(message.createdAt).toLocaleTimeString("zh-CN", {
              hour: "2-digit",
              minute: "2-digit",
              hour12: false,
            })}
          </time>
          <AssistantActions
            message={message}
            readOnly={readOnly}
            archived={archived}
            busy={busy}
            onCopy={onCopy}
            onRegenerate={onRegenerate}
            onFeedback={onFeedback}
          />
          {siblings ? (
            <BranchNavigation
              messageId={message.messageId}
              siblings={siblings}
              disabled={busy || archived || readOnly}
              onActivateAnswer={onActivateAnswer}
            />
          ) : null}
        </div>
      </div>
    </article>
  );
}
