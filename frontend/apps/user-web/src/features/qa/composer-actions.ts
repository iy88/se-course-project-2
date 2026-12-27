import {
  ApiError,
  generationOptionsRequest,
  type QaGenerationOptionsDraft,
} from "@project2/api-client";
import { CONTEXT_LIMIT_CODE, qaErrorMessage, snapshotFromError } from "./api";
import type { QaAttachmentView, QaGenerationAccepted, QaSessionSnapshot } from "./types";
import {
  acceptAndApply,
  buildGenerationRequest,
  hasInterveningTurn,
  validateDraft,
  type ConversationHandle,
  type EditingDraft,
} from "./workspace-requests";

export type ComposerError = string | { code: typeof CONTEXT_LIMIT_CODE; answerId?: string };

type Runtime = {
  options?: QaGenerationOptionsDraft;
  draft: string;
  editing: EditingDraft | null;
  attachments: QaAttachmentView[];
  attachmentsTouched: boolean;
  snapshot: QaSessionSnapshot | null;
  sendingRef: { current: boolean };
  ensureSession: () => Promise<string>;
  conversation: ConversationHandle;
  invalidateHistory: () => void;
  setSending: (value: boolean) => void;
  setComposerError: (value: ComposerError | null) => void;
  setActionError: (value: string | null) => void;
  setNotice: (value: string | null) => void;
  setDraft: (value: string) => void;
  setAttachments: (value: QaAttachmentView[]) => void;
  setAttachmentsTouched: (value: boolean) => void;
  setEditing: (value: EditingDraft | null) => void;
};

type GenerationResult =
  | { accepted: QaGenerationAccepted; requestEpoch: number }
  | { error: unknown; requestEpoch: number };

async function executeRequest(
  request: Parameters<typeof acceptAndApply>[1],
  runtime: Runtime,
): Promise<GenerationResult> {
  let requestEpoch = runtime.conversation.epoch();
  try {
    runtime.setActionError(null);
    runtime.setNotice(null);
    const sessionId = await runtime.ensureSession();
    requestEpoch = runtime.conversation.epoch();
    const accepted = await acceptAndApply(sessionId, request, runtime.conversation);
    runtime.invalidateHistory();
    return { accepted, requestEpoch };
  } catch (failure) {
    return { error: failure, requestEpoch };
  }
}

function reportFailure(runtime: Runtime, error: unknown, requestEpoch: number, answerId?: string) {
  if (runtime.conversation.epoch() !== requestEpoch) return;
  const errorSnapshot = snapshotFromError(error);
  if (errorSnapshot) runtime.conversation.applySnapshot(errorSnapshot, requestEpoch);
  if (error instanceof ApiError && error.code === CONTEXT_LIMIT_CODE) {
    runtime.setComposerError({ code: CONTEXT_LIMIT_CODE, answerId });
    return;
  }
  const setField = answerId ? runtime.setActionError : runtime.setComposerError;
  setField(qaErrorMessage(error));
}

export async function performSubmit(runtime: Runtime) {
  if (runtime.sendingRef.current) return;
  const text = runtime.draft;
  const validation = validateDraft(text, runtime.editing, runtime.attachments);
  if (validation) {
    runtime.setComposerError(validation);
    return;
  }
  runtime.sendingRef.current = true;
  runtime.setSending(true);
  runtime.setComposerError(null);
  const request = buildGenerationRequest(
    crypto.randomUUID(),
    text,
    runtime.editing,
    runtime.attachments,
    runtime.attachmentsTouched,
    runtime.snapshot,
    generationOptionsRequest(runtime.options),
  );
  const result = await executeRequest(request, runtime);
  if ("error" in result) {
    reportFailure(runtime, result.error, result.requestEpoch);
  } else {
    runtime.setDraft("");
    runtime.setAttachments([]);
    runtime.setAttachmentsTouched(false);
    runtime.setEditing(null);
    if (
      runtime.conversation.epoch() === result.requestEpoch &&
      hasInterveningTurn(runtime.snapshot, request, result.accepted)
    ) {
      runtime.setNotice("会话已更新，本条问题已追加到最新记录。");
    }
  }
  runtime.sendingRef.current = false;
  runtime.setSending(false);
}

export async function performRegenerate(runtime: Runtime, messageId: string) {
  if (runtime.sendingRef.current) return;
  runtime.sendingRef.current = true;
  runtime.setSending(true);
  runtime.setComposerError(null);
  const request = {
    requestId: crypto.randomUUID(),
    operation: "REGENERATE" as const,
    targetMessageId: messageId,
    options: generationOptionsRequest(runtime.options),
  };
  const result = await executeRequest(request, runtime);
  if ("error" in result) {
    reportFailure(runtime, result.error, result.requestEpoch, messageId);
  }
  runtime.sendingRef.current = false;
  runtime.setSending(false);
}
