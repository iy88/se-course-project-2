import { useCallback, useEffect, useRef, useState } from "react";
import type { AttachmentPickerProps, QaAttachmentView } from "@project2/api-client";
import { api } from "../../api";
import { componentErrorMessage } from "./qa-component-utils";

export type PendingUploadStatus = "hashing" | "uploading" | "confirming" | "error";

export type PendingUpload = {
  key: string;
  file: File;
  status: PendingUploadStatus;
  error?: string;
};

type Input = Pick<
  AttachmentPickerProps,
  "sessionId" | "value" | "onChange" | "onBusyChange" | "ensureSession"
>;

function mediaTypeOf(file: File): string {
  if (file.type.trim() !== "") return file.type;
  const lower = file.name.toLowerCase();
  if (lower.endsWith(".pdf")) return "application/pdf";
  if (lower.endsWith(".docx")) {
    return "application/vnd.openxmlformats-officedocument.wordprocessingml.document";
  }
  if (lower.endsWith(".pptx")) {
    return "application/vnd.openxmlformats-officedocument.presentationml.presentation";
  }
  if (lower.endsWith(".xlsx")) {
    return "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet";
  }
  if (lower.endsWith(".png")) return "image/png";
  if (lower.endsWith(".jpg") || lower.endsWith(".jpeg")) return "image/jpeg";
  if (lower.endsWith(".md")) return "text/markdown";
  if (lower.endsWith(".csv")) return "text/csv";
  if (lower.endsWith(".txt")) return "text/plain";
  return "application/octet-stream";
}

async function sha256Hex(file: File): Promise<string> {
  const digest = await crypto.subtle.digest("SHA-256", await file.arrayBuffer());
  return [...new Uint8Array(digest)].map((value) => value.toString(16).padStart(2, "0")).join("");
}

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
  const sessionIdRef = useRef(sessionId);
  sessionIdRef.current = sessionId;
  const ensureRef = useRef(ensureSession);
  ensureRef.current = ensureSession;
  const onChangeRef = useRef(onChange);
  onChangeRef.current = onChange;
  const onBusyChangeRef = useRef(onBusyChange);
  onBusyChangeRef.current = onBusyChange;
  const sessionPromise = useRef<Promise<string | null> | null>(null);
  const createdSessionRef = useRef<string | null>(null);

  const busy = pending.some((entry) => entry.status !== "error");

  useEffect(() => {
    if (sessionId) createdSessionRef.current = null;
  }, [sessionId]);

  useEffect(() => {
    onBusyChangeRef.current(busy);
  }, [busy]);

  useEffect(
    () => () => {
      onBusyChangeRef.current(false);
    },
    [],
  );

  const targetSession = useCallback(async (): Promise<string | null> => {
    const current = sessionIdRef.current ?? createdSessionRef.current;
    if (current) return current;
    const ensure = ensureRef.current;
    if (!ensure) {
      setSessionError("会话尚未创建，请稍后重试。");
      return null;
    }
    if (!sessionPromise.current) {
      sessionPromise.current = ensure()
        .then((created) => {
          createdSessionRef.current = created;
          setSessionError(undefined);
          return created;
        })
        .catch((error: unknown) => {
          setSessionError(componentErrorMessage(error));
          return null;
        })
        .finally(() => {
          sessionPromise.current = null;
        });
    }
    return sessionPromise.current;
  }, []);

  const updatePending = useCallback((key: string, patch: Partial<PendingUpload>) => {
    setPending((items) =>
      items.map((entry) => (entry.key === key ? { ...entry, ...patch } : entry)),
    );
  }, []);

  const run = useCallback(
    async (entry: PendingUpload) => {
      setSessionError(undefined);
      updatePending(entry.key, { status: "hashing", error: undefined });
      if (entry.file.size <= 0) {
        updatePending(entry.key, { status: "error", error: "不能上传空文件。" });
        return;
      }
      const target = await targetSession();
      if (!target) {
        updatePending(entry.key, { status: "error", error: "会话创建失败，请重试。" });
        return;
      }
      try {
        const checksum = await sha256Hex(entry.file);
        updatePending(entry.key, { status: "uploading" });
        const ticket = await api.qa.beginAttachmentUpload(target, {
          requestId: crypto.randomUUID(),
          filename: entry.file.name,
          fileSpec: {
            mediaType: mediaTypeOf(entry.file),
            sizeBytes: entry.file.size,
            checksumAlgorithm: "SHA-256",
            checksum,
          },
        });
        const uploaded = await fetch(ticket.putUrl, {
          method: "PUT",
          headers: ticket.requiredHeaders,
          body: entry.file,
        });
        if (!uploaded.ok) {
          throw new Error("附件上传失败，请重试。");
        }
        updatePending(entry.key, { status: "confirming" });
        const confirmed = await api.qa.confirmAttachmentUpload(target, ticket.uploadId);
        const current = valueRef.current;
        const exists = current.some((item) => item.attachmentId === confirmed.attachmentId);
        const next: QaAttachmentView[] = exists
          ? current.map((item) => (item.attachmentId === confirmed.attachmentId ? confirmed : item))
          : [...current, confirmed];
        valueRef.current = next;
        onChangeRef.current(next);
        setPending((items) => items.filter((item) => item.key !== entry.key));
      } catch (error) {
        updatePending(entry.key, { status: "error", error: componentErrorMessage(error) });
      }
    },
    [targetSession, updatePending],
  );

  const startFiles = useCallback(
    async (files: File[]) => {
      for (const file of files) {
        const entry: PendingUpload = { key: crypto.randomUUID(), file, status: "hashing" };
        setPending((items) => [...items, entry]);
        await run(entry);
      }
    },
    [run],
  );

  const retry = useCallback(
    (entry: PendingUpload) => {
      void run(entry);
    },
    [run],
  );

  const removePending = useCallback((key: string) => {
    setPending((items) => items.filter((entry) => entry.key !== key));
  }, []);

  const removeAttachment = useCallback((attachmentId: string) => {
    const next = valueRef.current.filter((item) => item.attachmentId !== attachmentId);
    valueRef.current = next;
    onChangeRef.current(next);
  }, []);

  return {
    busy,
    pending,
    sessionError,
    startFiles,
    retry,
    removePending,
    removeAttachment,
  };
}
