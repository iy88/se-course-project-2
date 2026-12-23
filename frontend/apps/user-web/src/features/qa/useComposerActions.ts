import { useRef, useState } from "react";
import {
  defaultGenerationOptionsDraft,
  normalizeOptionsForCapabilities,
} from "@project2/api-client";
import { performRegenerate, performSubmit, type ComposerError } from "./composer-actions";
import type { QaAttachmentView, QaUserMessage } from "./types";
import type { EditingDraft } from "./workspace-requests";
import type { useQaGateway } from "./useQaGateway";

type Gateway = ReturnType<typeof useQaGateway>;

export function useComposerActions(
  gateway: Gateway,
  setActionError: (message: string | null) => void,
  setNotice: (message: string | null) => void,
) {
  const [draft, setDraft] = useState("");
  const [attachments, setAttachments] = useState<QaAttachmentView[]>([]);
  const [attachmentBusy, setAttachmentBusy] = useState(false);
  const [attachmentsTouched, setAttachmentsTouched] = useState(false);
  const [editing, setEditing] = useState<EditingDraft | null>(null);
  const [sending, setSending] = useState(false);
  const [composerError, setComposerError] = useState<ComposerError | null>(null);
  const [options, setOptions] = useState(defaultGenerationOptionsDraft);
  const sendingRef = useRef(false);

  function runtime() {
    return {
      options: normalizeOptionsForCapabilities(options, gateway.capabilities),
      draft,
      editing,
      attachments,
      attachmentsTouched,
      snapshot: gateway.snapshot,
      sendingRef,
      ensureSession: gateway.ensureSession,
      conversation: gateway.conversation,
      invalidateHistory: gateway.invalidateHistory,
      setSending,
      setComposerError,
      setActionError,
      setNotice,
      setDraft,
      setAttachments,
      setAttachmentsTouched,
      setEditing,
    };
  }

  function beginEdit(message: QaUserMessage) {
    setEditing({
      messageId: message.messageId,
      backupDraft: draft,
      backupAttachments: attachments,
    });
    setDraft(message.text);
    setAttachments(message.attachments);
    setAttachmentsTouched(false);
    setComposerError(null);
    setActionError(null);
  }

  function cancelEdit() {
    setComposerError(null);
    if (editing) {
      setDraft(editing.backupDraft);
      setAttachments(editing.backupAttachments);
    }
    setEditing(null);
    setAttachmentsTouched(false);
  }

  return {
    options,
    setOptions,
    draft,
    setDraft,
    attachments,
    setAttachments,
    attachmentBusy,
    setAttachmentBusy,
    editing,
    sending,
    composerError,
    setComposerError,
    beginEdit,
    cancelEdit,
    submitGeneration: () => void performSubmit(runtime()),
    submitText: (text: string) => void performSubmit({ ...runtime(), draft: text }),
    regenerate: (messageId: string) => void performRegenerate(runtime(), messageId),
    changeAttachments: (value: QaAttachmentView[]) => {
      setComposerError(null);
      setAttachments(value);
      if (editing) setAttachmentsTouched(true);
    },
  };
}
