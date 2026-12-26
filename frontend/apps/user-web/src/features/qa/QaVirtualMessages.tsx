import { ThreadPrimitive } from "@assistant-ui/react";
import { useVirtualizer } from "@tanstack/react-virtual";
import { useImperativeHandle, useLayoutEffect, type RefObject } from "react";
import { QaAssistantThreadMessage } from "./AssistantMessage";
import { QaUserThreadMessage } from "./UserMessage";
import type { QaMessage } from "./types";

const MESSAGE_COMPONENTS = {
  UserMessage: QaUserThreadMessage,
  AssistantMessage: QaAssistantThreadMessage,
};

export type QaMessageScroll = {
  scrollRef: RefObject<HTMLDivElement | null>;
  jumpRef: RefObject<(() => void) | null>;
};

export function QaVirtualMessages({
  scrollRef,
  jumpRef,
  messages,
}: QaMessageScroll & { messages: readonly QaMessage[] }) {
  const virtualizer = useVirtualizer({
    count: messages.length,
    getScrollElement: () => scrollRef.current,
    estimateSize: () => 160,
    overscan: 4,
    anchorTo: "end",
    useAnimationFrameWithResizeObserver: true,
    getItemKey: (index) => messages[index]?.messageId ?? index,
  });

  // Track the end as estimated row heights are replaced by measured heights on first render.
  useLayoutEffect(() => {
    virtualizer.scrollToEnd();
  }, [virtualizer]);

  useImperativeHandle(jumpRef, () => () => virtualizer.scrollToEnd({ behavior: "smooth" }), [
    virtualizer,
  ]);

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
