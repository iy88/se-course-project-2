import { QaMessageListContent, type QaMessageListContentProps } from "./QaMessageListContent";
import { useMessageScroll } from "./useMessageScroll";

export function QaMessageArea(props: QaMessageListContentProps) {
  const { snapshot, activeSessionId } = props;
  const scroll = useMessageScroll(snapshot, activeSessionId);
  return (
    <div className="qa-message-scroll" ref={scroll.scrollRef} onScroll={scroll.onScroll}>
      <QaMessageListContent {...props} scrollRef={scroll.scrollRef} />
      {scroll.showJump ? (
        <button
          type="button"
          className="button button-secondary button-sm qa-jump-bottom"
          onClick={scroll.jumpToLatest}
        >
          回到最新
        </button>
      ) : null}
    </div>
  );
}
