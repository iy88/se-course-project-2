import { ThreadPrimitive } from "@assistant-ui/react";
import { ArrowDownIcon } from "./icons";
import { QaMessageListContent, type QaMessageListContentProps } from "./QaMessageListContent";
import { useMessageScroll } from "./useMessageScroll";

export function QaMessageArea(props: QaMessageListContentProps) {
  const { snapshot, activeSessionId } = props;
  const scroll = useMessageScroll(snapshot, activeSessionId);
  return (
    <ThreadPrimitive.Viewport
      className="qa-message-scroll"
      ref={scroll.scrollRef}
      onScroll={scroll.onScroll}
      autoScroll={false}
      scrollToBottomOnInitialize={false}
      scrollToBottomOnRunStart={false}
      scrollToBottomOnThreadSwitch={false}
    >
      <QaMessageListContent {...props} scrollRef={scroll.scrollRef} />
      {scroll.showJump ? (
        <button type="button" className="qa-jump-bottom" onClick={scroll.jumpToLatest}>
          <ArrowDownIcon />
          <span>回到最新</span>
        </button>
      ) : null}
    </ThreadPrimitive.Viewport>
  );
}
