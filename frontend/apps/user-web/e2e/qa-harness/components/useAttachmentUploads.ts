import { useEffect, useRef, useState } from "react";
import { qaApi, qaErrorMessage } from "../../../src/features/qa/api";
import { sha256Hex } from "../../../src/features/qa/format";
import type { QaAttachmentView } from "../../../src/features/qa/types";

export type PendingUpload = {
  key: string;
  file: File;
  status: "uploading" | "error";
  error?: string;
};

type HookInput = {
  sessionId: string | null;
  value: QaAttachmentView[];
  onChange: (value: QaAttachmentView[]) => void;
  onBusyChange: (busy: boolean) => void;
  ensureSession?: () => Promise<string>;
};

async function uploadFile(file: File, sessionId: string): Promise<QaAttachmentView> {
  const checksum = await sha256Hex(file);
  const uploadTicket = await qaApi.beginAttachmentUpload(sessionId, {
    requestId: crypto.randomUUID(),
    filename: file.name,
    fileSpec: {
      mediaType: file.type || "application/octet-stream",
      sizeBytes: file.size,
      checksumAlgorithm: "SHA-256",
      checksum,
    },
  });
  const put = await fetch(uploadTicket.putUrl, {
    method: "PUT",
    headers: uploadTicket.requiredHeaders,
    body: file,
  });
  if (!put.ok) throw new Error("附件上传失败，请重试。");
  return qaApi.confirmAttachment(sessionId, uploadTicket.uploadId);
}

export function useAttachmentUploads({
  sessionId,
  value,
  onChange,
  onBusyChange,
  ensureSession,
}: HookInput) {
  const valueRef = useRef(value);
  const sessionRef = useRef(sessionId);
  const [pending, setPending] = useState<PendingUpload[]>([]);
  const [sessionError, setSessionError] = useState<string | null>(null);
  const busy = pending.some((item) => item.status === "uploading");

  useEffect(() => {
    valueRef.current = value;
  }, [value]);
  useEffect(() => {
    if (sessionId) sessionRef.current = sessionId;
  }, [sessionId]);
  useEffect(() => {
    onBusyChange(busy);
  }, [busy, onBusyChange]);
  useEffect(() => () => onBusyChange(false), [onBusyChange]);

  function patch(key: string, update: Partial<PendingUpload>) {
    setPending((items) => items.map((item) => (item.key === key ? { ...item, ...update } : item)));
  }

  async function runUpload(entry: PendingUpload, targetSession: string) {
    patch(entry.key, { status: "uploading", error: undefined });
    try {
      const attachment = await uploadFile(entry.file, targetSession);
      const next = [
        ...valueRef.current.filter((item) => item.attachmentId !== attachment.attachmentId),
        attachment,
      ];
      valueRef.current = next;
      onChange(next);
      setPending((items) => items.filter((item) => item.key !== entry.key));
    } catch (failure) {
      patch(entry.key, { status: "error", error: qaErrorMessage(failure) });
    }
  }

  async function ensureTarget(): Promise<string | null> {
    if (sessionRef.current) return sessionRef.current;
    if (!ensureSession) {
      setSessionError("暂时无法创建会话，请稍后重试。");
      return null;
    }
    try {
      const created = await ensureSession();
      sessionRef.current = created;
      return created;
    } catch (failure) {
      setSessionError(qaErrorMessage(failure));
      return null;
    }
  }

  async function startFiles(files: File[]) {
    setSessionError(null);
    for (const file of files) {
      const target = await ensureTarget();
      if (!target) return;
      const entry: PendingUpload = { key: crypto.randomUUID(), file, status: "uploading" };
      setPending((items) => [...items, entry]);
      await runUpload(entry, target);
    }
  }

  function retry(entry: PendingUpload) {
    void ensureTarget().then((target) => {
      if (target) return runUpload(entry, target);
      return undefined;
    });
  }

  function removeAttachment(attachmentId: string) {
    const next = valueRef.current.filter((item) => item.attachmentId !== attachmentId);
    valueRef.current = next;
    onChange(next);
  }

  return {
    pending,
    busy,
    sessionError,
    startFiles,
    retry,
    removePending: (key: string) => setPending((items) => items.filter((item) => item.key !== key)),
    removeAttachment,
  };
}
