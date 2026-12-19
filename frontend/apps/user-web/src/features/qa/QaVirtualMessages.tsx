import { useVirtualizer } from "@tanstack/react-virtual";
import type { RefObject } from "react";
import { MessageRenderer } from "./MessageRenderer";
import type { MessageRendererProps } from "./message-types";
import type { QaAssistantMessage, QaCitationView, QaMessage, QaUserMessage } from "./types";

type VirtualMessagesProps = {
  scrollRef: RefObject<HTMLDivElement | null>;
  messages: readonly QaMessage[];
  sessionId: string | null;
  archived: boolean;
  busy: boolean;
  answerNotices: Record<string, { message?: string; retryable?: boolean }>;
  siblings: Map<string, NonNullable<MessageRendererProps["siblings"]>>;
  citations: readonly QaCitationView[];
  components: NonNullable<MessageRendererProps["components"]>;
  onCitationSelect: MessageRendererProps["onCitationSelect"];
  onEdit: (message: QaUserMessage) => void;
  onDelete: (message: QaUserMessage) => void;
  onRegenerate: (message: QaAssistantMessage) => void;
  onFeedback: MessageRendererProps["onFeedback"];
  onActivateAnswer: MessageRendererProps["onActivateAnswer"];
  onCopy: (message: QaAssistantMessage) => void;
};

export function QaVirtualMessages({
  scrollRef,
  messages,
  sessionId,
  archived,
  busy,
  answerNotices,
  siblings,
  citations,
  components,
  onCitationSelect,
  onEdit,
  onDelete,
  onRegenerate,
  onFeedback,
  onActivateAnswer,
  onCopy,
}: VirtualMessagesProps) {
  const virtualizer = useVirtualizer({
    count: messages.length,
    getScrollElement: () => scrollRef.current,
    estimateSize: () => 200,
    overscan: 4,
    getItemKey: (index) => messages[index]?.messageId ?? index,
  });
  return (
    <div
      className="qa-virtual-messages"
      style={{ height: `${virtualizer.getTotalSize()}px` }}
      aria-label="消息列表"
    >
      {virtualizer.getVirtualItems().map((virtualRow) => {
        const message = messages[virtualRow.index];
        if (!message) return null;
        return (
          <div
            key={virtualRow.key}
            ref={virtualizer.measureElement}
            data-index={virtualRow.index}
            className="qa-message-slot qa-virtual-message"
            style={{ transform: `translateY(${virtualRow.start}px)` }}
          >
            <MessageRenderer
              sessionId={sessionId}
              message={message}
              archived={archived}
              busy={busy}
              siblings={siblings.get(message.messageId)}
              answerNotice={
                message.role === "ASSISTANT" ? answerNotices[message.messageId] : undefined
              }
              citations={citations}
              components={components}
              onCitationSelect={onCitationSelect}
              onEdit={message.role === "USER" ? onEdit : undefined}
              onDelete={message.role === "USER" ? onDelete : undefined}
              onRegenerate={
                message.role === "ASSISTANT" ? (assistant) => onRegenerate(assistant) : undefined
              }
              onFeedback={onFeedback}
              onActivateAnswer={onActivateAnswer}
              onCopy={message.role === "ASSISTANT" ? (assistant) => onCopy(assistant) : undefined}
            />
          </div>
        );
      })}
    </div>
  );
}
