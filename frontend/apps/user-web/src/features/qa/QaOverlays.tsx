import type { QaComponents } from "./component-types";
import type { CitationTarget, FeedbackTarget } from "./useConversationActions";
import type { QaSessionSnapshot, QaUserMessage } from "./types";

export function QaCitationOverlay({
  citationPanel,
  snapshot,
  activeSessionId,
  isMobile,
  onClose,
  onSelect,
  onFeedback,
  onRetry,
  CitationPanel,
}: {
  citationPanel: CitationTarget | null;
  snapshot: QaSessionSnapshot | null;
  activeSessionId: string | null;
  isMobile: boolean;
  onClose: () => void;
  onSelect: (citationId: string) => void;
  onFeedback: (citation: { citationId: string }) => void;
  onRetry: () => void;
  CitationPanel: NonNullable<QaComponents["CitationPanel"]>;
}) {
  if (!citationPanel) return null;
  const matching = (snapshot?.sourceSummaries ?? []).filter(
    (citation) => citation.answerVersionId === citationPanel.answerVersionId,
  );
  return (
    <>
      {isMobile ? (
        <button
          type="button"
          className="qa-backdrop qa-backdrop-citation"
          aria-label="关闭引用面板"
          onClick={onClose}
        />
      ) : null}
      <CitationPanel
        sessionId={activeSessionId}
        answerVersionId={citationPanel.answerVersionId}
        citations={matching.length > 0 ? matching : (snapshot?.sourceSummaries ?? [])}
        selectedCitationId={citationPanel.citationId}
        onSelect={onSelect}
        onClose={onClose}
        onFeedback={onFeedback}
        onRetry={onRetry}
      />
    </>
  );
}

export function QaDeleteDialog({
  pendingDelete,
  onCancel,
  onConfirm,
}: {
  pendingDelete: QaUserMessage | null;
  onCancel: () => void;
  onConfirm: () => void;
}) {
  if (!pendingDelete) return null;
  return (
    <div className="qa-modal-backdrop" role="presentation" onClick={onCancel}>
      <div
        className="qa-modal"
        role="dialog"
        aria-modal="true"
        aria-labelledby="qa-delete-title"
        onClick={(event) => event.stopPropagation()}
      >
        <h2 id="qa-delete-title">删除这条提问？</h2>
        <p className="muted">删除后，该提问及其后续回答将从会话中隐藏，无法继续追问该分支。</p>
        <div className="qa-modal-actions">
          <button type="button" className="button button-secondary button-sm" onClick={onCancel}>
            取消
          </button>
          <button type="button" className="button button-sm qa-danger-button" onClick={onConfirm}>
            确认删除
          </button>
        </div>
      </div>
    </div>
  );
}

export function QaFeedbackDialog({
  feedbackTarget,
  disabled,
  onClose,
  onSubmitted,
  AnswerFeedbackAction,
}: {
  feedbackTarget: FeedbackTarget | null;
  disabled: boolean;
  onClose: () => void;
  onSubmitted: () => void;
  AnswerFeedbackAction: NonNullable<QaComponents["AnswerFeedbackAction"]>;
}) {
  if (!feedbackTarget) return null;
  return (
    <div className="qa-modal-backdrop" role="presentation" onClick={onClose}>
      <div
        className="qa-modal qa-feedback-modal"
        role="dialog"
        aria-modal="true"
        aria-label="反馈"
        onClick={(event) => event.stopPropagation()}
      >
        <button type="button" className="qa-modal-close" aria-label="关闭反馈" onClick={onClose}>
          关闭反馈
        </button>
        <AnswerFeedbackAction
          targetType={feedbackTarget.targetType}
          targetId={feedbackTarget.targetId}
          disabled={disabled}
          onCancel={onClose}
          onSubmitted={onSubmitted}
        />
      </div>
    </div>
  );
}
