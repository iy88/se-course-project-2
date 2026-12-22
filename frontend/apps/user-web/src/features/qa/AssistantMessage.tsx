import { MessagePrimitive } from "@assistant-ui/react";
import { useQaMessageView, useThreadQaMessage } from "./QaMessageContext";
import { QaReasoningPart, QaTextPart } from "./QaMessageParts";
import {
  AssistantActions,
  BranchNavigation,
  FailureBox,
  TokenUsageToggle,
} from "./message-components";

const PART_COMPONENTS = { Text: QaTextPart, Reasoning: QaReasoningPart };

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
        <MessagePrimitive.Parts
          components={PART_COMPONENTS}
          unstable_showEmptyOnNonTextEnd={false}
        />
      </div>
      {message.status === "FAILED" ? (
        <FailureBox
          message={message}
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
