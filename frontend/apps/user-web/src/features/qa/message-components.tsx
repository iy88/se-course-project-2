import { useState, type ReactNode } from "react";
import { CONTEXT_LIMIT_CODE } from "./api";
import { ContextLimitAlert, questionEditor } from "./ContextLimitAlert";
import {
  ChevronLeftIcon,
  ChevronRightIcon,
  CopyIcon,
  FeedbackIcon,
  InfoIcon,
  RefreshIcon,
} from "./icons";
import type { QaMessageViewValue } from "./QaMessageContext";
import type {
  QaAssistantMessage,
  QaQueryTokenUsage,
  QaSiblingNavigation,
  QaSessionSnapshot,
} from "./types";

export function QaIconButton({
  label,
  title,
  onClick,
  disabled,
  expanded,
  className,
  children,
}: {
  label: string;
  title?: string;
  onClick?: () => void;
  disabled?: boolean;
  expanded?: boolean;
  className?: string;
  children: ReactNode;
}) {
  return (
    <button
      type="button"
      className={`qa-icon-button${className ? ` ${className}` : ""}`}
      aria-label={label}
      title={title ?? label}
      aria-expanded={expanded}
      disabled={disabled}
      onClick={onClick}
    >
      {children}
    </button>
  );
}

function usageField(label: string, status: QaQueryTokenUsage["inputStatus"], value: number | null) {
  if (status === "KNOWN" && value !== null) return `${label} ${value}`;
  if (status === "PARTIAL")
    return value === null ? `${label} 用量缺失` : `${label} ${value}（部分）`;
  return `${label} 用量缺失`;
}

export function TokenUsageToggle({ usage }: { usage: QaQueryTokenUsage }) {
  const [open, setOpen] = useState(false);
  const fields = [
    [usage?.inputStatus, usage?.inputTokens],
    [usage?.outputStatus, usage?.outputTokens],
    [usage?.cacheHitStatus, usage?.cacheHitInputTokens],
  ] as const;
  if (
    !fields.some(([status, value]) => (status === "KNOWN" || status === "PARTIAL") && value != null)
  )
    return <span className="qa-token-usage">用量缺失</span>;
  const incomplete = fields.some(([status, value]) => status !== "KNOWN" || value == null);
  const text = [
    usageField("输入", usage.inputStatus, usage.inputTokens),
    usageField("输出", usage.outputStatus, usage.outputTokens),
    usageField("缓存命中", usage.cacheHitStatus, usage.cacheHitInputTokens),
  ].join(" · ");
  return (
    <span className="qa-usage">
      <QaIconButton
        label="查看用量"
        title="查看本轮 Token 用量"
        expanded={open}
        onClick={() => setOpen((value) => !value)}
      >
        <InfoIcon />
      </QaIconButton>
      {incomplete ? <span className="qa-token-usage">部分用量缺失</span> : null}
      {open ? <span className="qa-token-usage">{text}</span> : null}
    </span>
  );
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
  const targetFor = (targetIndex: number): string | undefined =>
    siblings.siblingAnswerIds?.[targetIndex] ?? siblings.siblingIds[targetIndex];
  const previous = index > 0 ? targetFor(index - 1) : undefined;
  const next = index + 1 < siblings.siblingIds.length ? targetFor(index + 1) : undefined;
  return (
    <div className="qa-branch-nav" aria-label={`消息 ${messageId} 的版本`}>
      <QaIconButton
        label="上一版本"
        disabled={!onActivateAnswer || !previous || disabled}
        onClick={() => previous && onActivateAnswer?.(previous)}
      >
        <ChevronLeftIcon />
      </QaIconButton>
      <span className="qa-branch-position">
        版本 {index + 1} / {siblings.siblingIds.length}
      </span>
      <QaIconButton
        label="下一版本"
        disabled={!onActivateAnswer || !next || disabled}
        onClick={() => next && onActivateAnswer?.(next)}
      >
        <ChevronRightIcon />
      </QaIconButton>
    </div>
  );
}

export function AssistantActions({
  message,
  view,
}: {
  message: QaAssistantMessage;
  view: QaMessageViewValue;
}) {
  const terminal = message.status === "COMPLETED" || message.status === "FAILED";
  function copy() {
    if (view.onCopy) view.onCopy(message);
    else if (typeof navigator !== "undefined" && navigator.clipboard) {
      void navigator.clipboard.writeText(message.content);
    }
  }
  return (
    <div className="qa-message-actions">
      {terminal ? (
        <QaIconButton label="复制" title="复制回答" onClick={copy}>
          <CopyIcon />
        </QaIconButton>
      ) : null}
      {message.status === "COMPLETED" && !view.archived && view.onRegenerate ? (
        <QaIconButton
          label="重新生成"
          title="重新生成回答"
          disabled={view.busy}
          onClick={() => view.onRegenerate?.(message)}
        >
          <RefreshIcon />
        </QaIconButton>
      ) : null}
      {terminal && !view.archived && view.onFeedback ? (
        <QaIconButton
          label="反馈"
          title="反馈回答"
          disabled={view.busy}
          onClick={() => view.onFeedback?.("answer", message.messageId)}
        >
          <FeedbackIcon />
        </QaIconButton>
      ) : null}
    </div>
  );
}

const failureMessages: Record<string, string> = {
  MODEL_FAILURE: "回答生成失败，请稍后重试。",
  MODEL_BUDGET_EXCEEDED: "模型调用额度已用完，请稍后重试。",
  MODEL_BUDGET_CONCURRENCY_LIMITED: "当前问答人数较多，请稍后重试。",
  QA_CALL_TRACE_FAILED: "回答记录失败，请重新生成。",
  QA_STREAM_WRITE_FAILED: "回答记录失败，请重新生成。",
  QA_OUTPUT_RECORD_FAILED: "回答记录失败，请重新生成。",
  QA_COMPLETION_CREDENTIAL_INVALID: "回答记录不完整，请重新生成。",
  QA_ANSWER_EMPTY: "模型未返回回答正文，请重新生成。",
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
  snapshot,
  onEdit,
  notice,
  readOnly,
  archived,
  busy,
  onRegenerate,
}: {
  message: QaAssistantMessage;
  snapshot: QaSessionSnapshot | null;
  onEdit?: QaMessageViewValue["onEdit"];
  notice?: { message?: string; retryable?: boolean };
  readOnly?: boolean;
  archived?: boolean;
  busy?: boolean;
  onRegenerate?: (message: QaAssistantMessage) => void;
}) {
  if (message.failureCode === CONTEXT_LIMIT_CODE) {
    return (
      <ContextLimitAlert
        disabled={busy}
        onEdit={
          readOnly || archived ? undefined : questionEditor(snapshot, message.messageId, onEdit)
        }
      />
    );
  }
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
