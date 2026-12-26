import { ThreadPrimitive } from "@assistant-ui/react";
import { ArrowDownIcon } from "./icons";
import { QaMessageListContent, type QaMessageListContentProps } from "./QaMessageListContent";
import { useMessageScroll } from "./useMessageScroll";

export function QaMessageArea(props: QaMessageListContentProps) {
  const { snapshot, activeSessionId, olderMessages } = props;
  const scroll = useMessageScroll(snapshot, activeSessionId);
  return (
    <ThreadPrimitive.Viewport
      className="qa-message-scroll"
      ref={scroll.scrollRef}
      onScroll={(event) => {
        scroll.onScroll(event);
        if (
          event.currentTarget.scrollTop < 240 &&
          olderMessages.available &&
          !olderMessages.failed
        ) {
          void olderMessages.load();
        }
      }}
      autoScroll={false}
      scrollToBottomOnInitialize={false}
      scrollToBottomOnRunStart={false}
      scrollToBottomOnThreadSwitch={false}
    >
      <QaMessageListContent {...props} scroll={scroll} />
      {scroll.showJump ? (
        <button type="button" className="qa-jump-bottom" onClick={scroll.jumpToLatest}>
          <ArrowDownIcon />
          <span>回到最新</span>
        </button>
      ) : null}
    </ThreadPrimitive.Viewport>
  );
}
