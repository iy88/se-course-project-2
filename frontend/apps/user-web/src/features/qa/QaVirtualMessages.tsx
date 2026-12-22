import { ThreadPrimitive } from "@assistant-ui/react";
import { useVirtualizer } from "@tanstack/react-virtual";
import type { RefObject } from "react";
import { QaAssistantThreadMessage } from "./AssistantMessage";
import { QaUserThreadMessage } from "./UserMessage";
import type { QaMessage } from "./types";

const MESSAGE_COMPONENTS = {
  UserMessage: QaUserThreadMessage,
  AssistantMessage: QaAssistantThreadMessage,
};

export function QaVirtualMessages({
  scrollRef,
  messages,
}: {
  scrollRef: RefObject<HTMLDivElement | null>;
  messages: readonly QaMessage[];
}) {
  const virtualizer = useVirtualizer({
    count: messages.length,
    getScrollElement: () => scrollRef.current,
    estimateSize: () => 160,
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
            <ThreadPrimitive.Unstable_MessageById
              messageId={message.messageId}
              components={MESSAGE_COMPONENTS}
            />
          </div>
        );
      })}
    </div>
  );
}
