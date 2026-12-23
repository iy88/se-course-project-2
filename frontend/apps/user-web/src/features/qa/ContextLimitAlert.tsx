import { CONTEXT_LIMIT_CODE, CONTEXT_LIMIT_MESSAGE } from "./api";
import type { QaSessionSnapshot, QaUserMessage } from "./types";

export function questionEditor(
  snapshot: QaSessionSnapshot | null,
  answerId: string,
  onEdit?: (question: QaUserMessage) => void,
) {
  const answer = snapshot?.messages.find((item) => item.messageId === answerId);
  if (!onEdit || answer?.role !== "ASSISTANT" || !answer.parentMessageId) return undefined;
  const question = snapshot?.messages.find((item) => item.messageId === answer.parentMessageId);
  return question?.role === "USER" ? () => onEdit(question) : undefined;
}

export function ContextLimitAlert({
  onEdit,
  disabled,
}: {
  onEdit?: () => void;
  disabled?: boolean;
}) {
  return (
    <div className="qa-failure-box" role="alert" data-failure-code={CONTEXT_LIMIT_CODE}>
      <span>{CONTEXT_LIMIT_MESSAGE}</span>
      <div className="qa-context-actions">
        {onEdit ? (
          <button
            type="button"
            className="button button-secondary button-sm"
            disabled={disabled}
            onClick={onEdit}
          >
            编辑问题
          </button>
        ) : null}
        <a
          className="button button-secondary button-sm"
          href="/qa"
          target="_blank"
          rel="noopener noreferrer"
          title="在新标签页中打开，保留当前对话和草稿"
        >
          新建对话
        </a>
      </div>
    </div>
  );
}
