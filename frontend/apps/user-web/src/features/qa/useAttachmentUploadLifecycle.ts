import { useEffect, type Dispatch, type SetStateAction } from "react";
import type { PendingUpload, UploadTask } from "./attachment-upload-flow";

export function useAttachmentUploadLifecycle(args: {
  busy: boolean;
  sessionId: string | null;
  onBusyChangeRef: { current: (busy: boolean) => void };
  mountedRef: { current: boolean };
  scopeRef: { current: number };
  previousSessionRef: { current: string | null };
  tasksRef: { current: Map<string, UploadTask> };
  setPending: Dispatch<SetStateAction<PendingUpload[]>>;
  setSessionError: Dispatch<SetStateAction<string | undefined>>;
}) {
  const {
    busy,
    sessionId,
    onBusyChangeRef,
    mountedRef,
    scopeRef,
    previousSessionRef,
    tasksRef,
    setPending,
    setSessionError,
  } = args;
  useEffect(() => {
    onBusyChangeRef.current(busy);
  }, [busy]);

  useEffect(() => {
    mountedRef.current = true;
    return () => {
      mountedRef.current = false;
      onBusyChangeRef.current(false);
    };
  }, []);

  useEffect(() => {
    const previous = previousSessionRef.current;
    if (previous !== null && previous !== sessionId) {
      scopeRef.current += 1;
      tasksRef.current.clear();
      setPending([]);
      setSessionError(undefined);
    }
    previousSessionRef.current = sessionId;
  }, [sessionId]);
}
