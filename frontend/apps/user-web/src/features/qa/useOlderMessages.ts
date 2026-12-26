import { useEffect, useRef, useState, type RefObject } from "react";
import { api } from "../../api";
import { prependHistory, previousAnswer } from "#qa-message-pages";
import type { QaConversationState } from "./stream";
import type { QaSessionSnapshot } from "./types";

export function useOlderMessages(
  snapshot: QaSessionSnapshot | null,
  current: RefObject<QaConversationState | null>,
  epoch: RefObject<number>,
  update: (next: QaConversationState) => void,
) {
  const cursor = previousAnswer(snapshot);
  const pending = useRef<AbortController | null>(null);
  const [loading, setLoading] = useState(false);
  const [failed, setFailed] = useState(false);
  const revision = snapshot?.historyRevision;
  const sessionId = snapshot?.sessionId;

  useEffect(() => {
    setLoading(false);
    setFailed(false);
    return () => {
      pending.current?.abort();
      pending.current = null;
    };
  }, [cursor, revision, sessionId]);

  async function load() {
    if (!sessionId || !cursor || pending.current) return;
    const controller = new AbortController();
    pending.current = controller;
    const requestEpoch = epoch.current;
    const stale = () => controller.signal.aborted || epoch.current !== requestEpoch;
    setLoading(true);
    setFailed(false);
    try {
      const page = await api.qa.getSession(sessionId, cursor, controller.signal);
      const live = current.current;
      if (
        stale() ||
        !live ||
        live.snapshot.historyRevision !== revision ||
        previousAnswer(live.snapshot) !== cursor
      )
        return;
      const merged = prependHistory(live.snapshot, page);
      if (merged) update({ ...live, snapshot: merged });
      else setFailed(true);
    } catch {
      if (!stale()) setFailed(true);
    } finally {
      if (pending.current === controller) {
        pending.current = null;
        setLoading(false);
      }
    }
  }

  return { available: Boolean(cursor), loading, failed, load };
}
