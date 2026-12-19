import type { ComponentType } from "react";
import type { CitationMarkProps } from "./component-types";
import { QaMarkdown } from "./markdown";
import { partKindLabel } from "./stream";
import type {
  QaAssistantMessage,
  QaCitationView,
  QaPartView,
  QaQueryTokenUsage,
  QaSiblingNavigation,
  QaUserMessage,
} from "./types";

function usageField(label: string, status: QaQueryTokenUsage["inputStatus"], value: number | null) {
  if (status === "KNOWN") return `${label} ${value ?? 0}`;
  if (status === "PARTIAL")
    return value === null ? `${label} 部分未知` : `${label} ${value}（部分）`;
  if (status === "PENDING") return `${label} 统计中`;
  return `${label} 未知`;
}

export function QueryTokenUsageLine({ usage }: { usage: QaQueryTokenUsage }) {
  const text = [
    usageField("输入", usage.inputStatus, usage.inputTokens),
    usageField("输出", usage.outputStatus, usage.outputTokens),
    usageField("缓存命中", usage.cacheHitStatus, usage.cacheHitInputTokens),
  ].join(" · ");
  return <p className="qa-token-usage">{text}</p>;
}

export function BranchNavigation({
  messageId,
  siblings,
  disabled,
  onActivateAnswer,
}: {
  messageId: string;
  siblings: QaSiblingNavigation;
  disabled?: boolean;
  onActivateAnswer?: (answerVersionId: string) => void;
}) {
  if (siblings.siblingIds.length <= 1) return null;
  const index = Math.max(0, Math.min(siblings.siblingIds.length - 1, siblings.selectedIndex));
  const previousIndex = index - 1;
  const nextIndex = index + 1;
  const targetFor = (targetIndex: number): string | undefined =>
    siblings.siblingAnswerIds?.[targetIndex] ?? siblings.siblingIds[targetIndex];
  const previous = previousIndex >= 0 ? targetFor(previousIndex) : undefined;
  const next = nextIndex < siblings.siblingIds.length ? targetFor(nextIndex) : undefined;
  return (
    <div className="qa-branch-nav" aria-label={`消息 ${messageId} 的版本`}>
      <button
        type="button"
        className="button button-secondary button-sm"
        disabled={!onActivateAnswer || !previous || disabled}
        onClick={() => previous && onActivateAnswer?.(previous)}
      >
        上一版本
      </button>
      <span className="qa-branch-position">
        版本 {index + 1} / {siblings.siblingIds.length}
      </span>
      <button
        type="button"
        className="button button-secondary button-sm"
        disabled={!onActivateAnswer || !next || disabled}
        onClick={() => next && onActivateAnswer?.(next)}
      >
        下一版本
      </button>
    </div>
  );
}

export function PartView({
  part,
  citations,
  onCitationSelect,
  answerVersionId,
  CitationMark,
}: {
  part: QaPartView;
  citations: readonly QaCitationView[];
  onCitationSelect?: (citationId: string, answerVersionId: string) => void;
  answerVersionId: string;
  CitationMark: ComponentType<CitationMarkProps>;
}) {
  const positions = new Map<string, number>();
  citations.forEach((citation, index) => {
    if (!positions.has(citation.citationId)) positions.set(citation.citationId, index + 1);
  });
  return (
    <div className={`qa-answer-part qa-part-${part.kind.toLowerCase()}`} data-part-id={part.partId}>
      {part.kind !== "REASONING_SUMMARY" ? (
        <span className="qa-part-tag">{partKindLabel(part.kind)}</span>
      ) : null}
      <QaMarkdown markdown={part.markdown} />
      {part.citationIds.length > 0 ? (
        <div className="qa-citation-marks" aria-label="引用">
          {part.citationIds.map((citationId, index) => {
            const found = citations.findIndex((citation) => citation.citationId === citationId);
            const label = positions.get(citationId) ?? (found >= 0 ? found + 1 : index + 1);
            return (
              <CitationMark
                key={`${citationId}-${index}`}
                citationId={citationId}
                label={String(label)}
                onSelect={(selected) => onCitationSelect?.(selected, answerVersionId)}
              />
            );
          })}
        </div>
      ) : null}
    </div>
  );
}

const failureMessages: Record<string, string> = {
  MODEL_FAILURE: "回答生成失败，请稍后重试。",
  MODEL_BUDGET_EXCEEDED: "模型调用额度已用完，请稍后重试。",
  MODEL_BUDGET_CONCURRENCY_LIMITED: "当前问答人数较多，请稍后重试。",
  QA_CONTEXT_LIMIT_EXCEEDED: "本轮输入超出上下文上限，请缩短输入或新建会话。",
  QA_CONTEXT_COUNT_UNAVAILABLE: "暂时无法确认上下文用量，请稍后重试。",
  SOURCE_UNAVAILABLE: "引用的资料当前不可用，请稍后重试。",
};

export function failureMessage(code?: string | null, notice?: string | null): string {
  if (notice && notice.trim() !== "") return notice.trim();
  const mapped = code ? failureMessages[code] : undefined;
  return mapped ?? "回答生成失败，请稍后重试。";
}

export function FailureBox({
  message,
  notice,
  readOnly,
  archived,
  busy,
  onRegenerate,
}: {
  message: QaAssistantMessage;
  notice?: { message?: string; retryable?: boolean };
  readOnly?: boolean;
  archived?: boolean;
  busy?: boolean;
  onRegenerate?: (message: QaAssistantMessage) => void;
}) {
  return (
    <div
      className="qa-failure-box"
      role="alert"
      data-failure-code={message.failureCode ?? undefined}
    >
      <p>{failureMessage(message.failureCode, notice?.message)}</p>
      {!readOnly && !archived && onRegenerate ? (
        <button
          type="button"
          className="button button-secondary button-sm"
          disabled={busy}
          onClick={() => onRegenerate(message)}
        >
          重试
        </button>
      ) : null}
    </div>
  );
}

export function UserMessageMeta({
  message,
  readOnly,
  archived,
  busy,
  siblings,
  onEdit,
  onDelete,
  onActivateAnswer,
}: {
  message: QaUserMessage;
  readOnly?: boolean;
  archived?: boolean;
  busy?: boolean;
  siblings?: QaSiblingNavigation;
  onEdit?: (message: QaUserMessage) => void;
  onDelete?: (message: QaUserMessage) => void;
  onActivateAnswer?: (answerVersionId: string) => void;
}) {
  return (
    <div className="qa-message-meta">
      <time dateTime={message.createdAt}>
        {new Date(message.createdAt).toLocaleTimeString("zh-CN", {
          hour: "2-digit",
          minute: "2-digit",
          hour12: false,
        })}
      </time>
      {!readOnly && !archived ? (
        <div className="qa-message-actions">
          {onEdit ? (
            <button
              type="button"
              className="link-button"
              disabled={busy}
              onClick={() => onEdit(message)}
            >
              编辑
            </button>
          ) : null}
          {onDelete ? (
            <button
              type="button"
              className="link-button qa-danger-link"
              disabled={busy}
              onClick={() => onDelete(message)}
            >
              删除
            </button>
          ) : null}
        </div>
      ) : null}
      {siblings ? (
        <BranchNavigation
          messageId={message.messageId}
          siblings={siblings}
          disabled={busy || archived || readOnly}
          onActivateAnswer={onActivateAnswer}
        />
      ) : null}
    </div>
  );
}
