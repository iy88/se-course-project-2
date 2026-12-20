import { useEffect, useRef, useState } from "react";
import type { QaSessionSnapshot } from "./types";
import { mergeMessagesSignature } from "./workspace-utils";

export function useMessageScroll(
  snapshot: QaSessionSnapshot | null,
  activeSessionId: string | null,
) {
  const scrollRef = useRef<HTMLDivElement>(null);
  const [atBottom, setAtBottom] = useState(true);
  const atBottomRef = useRef(true);
  const loadedSessionRef = useRef<string | null>(null);
  const signature = mergeMessagesSignature(snapshot);

  useEffect(() => {
    const container = scrollRef.current;
    if (!container || !snapshot) return;
    if (loadedSessionRef.current !== activeSessionId) {
      loadedSessionRef.current = activeSessionId;
      container.scrollTop = container.scrollHeight;
      atBottomRef.current = true;
      setAtBottom(true);
      return;
    }
    if (atBottomRef.current) container.scrollTop = container.scrollHeight;
  }, [signature, activeSessionId, snapshot]);

  useEffect(() => {
    const container = scrollRef.current;
    const content = container?.firstElementChild;
    if (!container || !content || typeof ResizeObserver === "undefined") return;
    const observer = new ResizeObserver(() => {
      if (atBottomRef.current) container.scrollTop = container.scrollHeight;
    });
    observer.observe(content);
    return () => observer.disconnect();
  }, []);

  function onScroll(event: React.UIEvent<HTMLDivElement>) {
    const target = event.currentTarget;
    const nearBottom = target.scrollHeight - target.scrollTop - target.clientHeight < 80;
    atBottomRef.current = nearBottom;
    setAtBottom(nearBottom);
  }

  function jumpToLatest() {
    const container = scrollRef.current;
    if (!container) return;
    container.scrollTo({ top: container.scrollHeight, behavior: "smooth" });
    atBottomRef.current = true;
    setAtBottom(true);
  }

  const showJump = !atBottom && snapshot !== null && snapshot.messages.length > 0;
  return { scrollRef, showJump, onScroll, jumpToLatest };
}
