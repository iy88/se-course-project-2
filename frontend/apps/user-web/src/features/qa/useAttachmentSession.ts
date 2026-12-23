import { useCallback, useEffect, useRef } from "react";
import { componentErrorMessage } from "./qa-component-utils";

async function createSessionOnce(
  ensure: () => Promise<string>,
  callbacks: {
    onCreated: (id: string) => void;
    onError: (message: string) => void;
    onSettled: () => void;
  },
): Promise<string | null> {
  try {
    const created = await ensure();
    callbacks.onCreated(created);
    return created;
  } catch (error) {
    callbacks.onError(componentErrorMessage(error));
    return null;
  } finally {
    callbacks.onSettled();
  }
}

export function useSessionTarget(
  sessionId: string | null,
  ensureSession: (() => Promise<string>) | undefined,
  setSessionError: (message: string | undefined) => void,
): () => Promise<string | null> {
  const sessionIdRef = useRef(sessionId);
  sessionIdRef.current = sessionId;
  const ensureRef = useRef(ensureSession);
  ensureRef.current = ensureSession;
  const sessionPromise = useRef<Promise<string | null> | null>(null);
  const createdSessionRef = useRef<string | null>(null);

  useEffect(() => {
    if (sessionId) createdSessionRef.current = null;
  }, [sessionId]);

  return useCallback(async (): Promise<string | null> => {
    const current = sessionIdRef.current ?? createdSessionRef.current;
    if (current) return current;
    const ensure = ensureRef.current;
    if (!ensure) {
      setSessionError("会话尚未创建，请稍后重试。");
      return null;
    }
    if (!sessionPromise.current) {
      sessionPromise.current = createSessionOnce(ensure, {
        onCreated: (created) => {
          createdSessionRef.current = created;
          setSessionError(undefined);
        },
        onError: (message) => setSessionError(message),
        onSettled: () => {
          sessionPromise.current = null;
        },
      });
    }
    return sessionPromise.current;
  }, [setSessionError]);
}
