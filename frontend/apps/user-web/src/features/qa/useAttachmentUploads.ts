import { useCallback, useRef, useState } from "react";
import { type AttachmentPickerProps, type QaAttachmentView } from "@project2/api-client";
import {
  mergeAttachmentValue,
  runUploadTask,
  type PendingUpload,
  type UploadTask,
} from "./attachment-upload-flow";
import { useAttachmentUploadLifecycle } from "./useAttachmentUploadLifecycle";
import { useSessionTarget } from "./useAttachmentSession";

export type { PendingUpload, PendingUploadStatus } from "./attachment-upload-flow";

type Input = Pick<
  AttachmentPickerProps,
  "sessionId" | "value" | "onChange" | "onBusyChange" | "ensureSession"
>;

export function useAttachmentUploads({
  sessionId,
  value,
  onChange,
  onBusyChange,
  ensureSession,
}: Input) {
  const [pending, setPending] = useState<PendingUpload[]>([]);
  const [sessionError, setSessionError] = useState<string | undefined>(undefined);
  const valueRef = useRef(value);
  valueRef.current = value;
  const onChangeRef = useRef(onChange);
  onChangeRef.current = onChange;
  const onBusyChangeRef = useRef(onBusyChange);
  onBusyChangeRef.current = onBusyChange;
  const mountedRef = useRef(true);
  const scopeRef = useRef(0);
  const previousSessionRef = useRef(sessionId);
  const sessionIdRef = useRef(sessionId);
  sessionIdRef.current = sessionId;
  const tasksRef = useRef(new Map<string, UploadTask>());
  const busy = pending.some((entry) => entry.status !== "error");

  useAttachmentUploadLifecycle({
    busy,
    sessionId,
    onBusyChangeRef,
    mountedRef,
    scopeRef,
    previousSessionRef,
    tasksRef,
    setPending,
    setSessionError,
  });

  const targetSession = useSessionTarget(sessionId, ensureSession, setSessionError);

  const updatePending = useCallback((key: string, patch: Partial<PendingUpload>) => {
    if (!mountedRef.current) return;
    setPending((items) =>
      items.map((entry) => (entry.key === key ? { ...entry, ...patch } : entry)),
    );
  }, []);

  const isCurrent = useCallback((scope: number, target: string): boolean => {
    if (!mountedRef.current || scope !== scopeRef.current) return false;
    const current = sessionIdRef.current;
    return current === null || current === target;
  }, []);

  const commitConfirmed = useCallback(
    (key: string, confirmed: QaAttachmentView, scope: number, target: string) => {
      if (!isCurrent(scope, target) || !tasksRef.current.has(key)) return;
      const current = valueRef.current;
      const next = mergeAttachmentValue(current, confirmed);
      valueRef.current = next;
      onChangeRef.current(next);
      tasksRef.current.delete(key);
      setPending((items) => items.filter((entry) => entry.key !== key));
    },
    [isCurrent],
  );

  async function runUpload(task: UploadTask) {
    await runUploadTask(task, {
      targetSession,
      isCurrent,
      updatePending,
      commitConfirmed,
    });
  }

  return {
    busy,
    pending,
    sessionError,
    startFiles: async (files: File[]) => {
      setSessionError(undefined);
      for (const file of files) {
        const entry: UploadTask = {
          key: crypto.randomUUID(),
          file,
          scope: scopeRef.current,
          requestId: crypto.randomUUID(),
          needsConfirmReplay: false,
        };
        tasksRef.current.set(entry.key, entry);
        setPending((items) => [...items, { key: entry.key, file, status: "hashing", progress: 0 }]);
        await runUpload(entry);
      }
    },
    retry: (entry: PendingUpload) => {
      const task = tasksRef.current.get(entry.key);
      if (task) void runUpload(task);
    },
    removePending: (key: string) => {
      tasksRef.current.delete(key);
      setPending((items) => items.filter((entry) => entry.key !== key));
    },
    removeAttachment: (attachmentId: string) => {
      const next = valueRef.current.filter((item) => item.attachmentId !== attachmentId);
      valueRef.current = next;
      onChangeRef.current(next);
    },
  };
}
