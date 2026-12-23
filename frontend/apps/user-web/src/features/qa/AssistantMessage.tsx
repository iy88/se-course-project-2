import { MessagePrimitive } from "@assistant-ui/react";
import { useQaMessageView, useThreadQaMessage } from "./QaMessageContext";
import { QaAnswerBody, QaThinkingPanel } from "./QaMessageParts";
import {
  AssistantActions,
  BranchNavigation,
  FailureBox,
  TokenUsageToggle,
} from "./message-components";

export function QaAssistantThreadMessage() {
  const message = useThreadQaMessage();
  const view = useQaMessageView();
  if (!message || message.role !== "ASSISTANT" || !view) return null;
  const siblings = view.siblings.get(message.messageId);
  const answerNotice = view.answerNotices[message.messageId];
  const processing = message.status === "QUEUED" || message.status === "RUNNING";
  const showFooter = !processing || siblings !== undefined;
  return (
    <MessagePrimitive.Root className="qa-message qa-message-assistant">
      <div className="qa-answer-parts">
        <QaThinkingPanel message={message} />
        <QaAnswerBody message={message} />
      </div>
      {message.status === "FAILED" ? (
        <FailureBox
          message={message}
          snapshot={view.snapshot}
          onEdit={view.onEdit}
          notice={answerNotice}
          archived={view.archived}
          busy={view.busy}
          onRegenerate={view.onRegenerate}
        />
      ) : null}
      {showFooter ? (
        <div className="qa-message-footer">
          <div className="qa-message-footer-left">
            <AssistantActions message={message} view={view} />
            {!processing ? <TokenUsageToggle usage={message.queryTokenUsage} /> : null}
          </div>
          {siblings ? (
            <BranchNavigation
              messageId={message.messageId}
              siblings={siblings}
              disabled={view.busy || view.archived}
              onActivateAnswer={view.onActivateAnswer}
            />
          ) : null}
        </div>
      ) : null}
    </MessagePrimitive.Root>
  );
}
