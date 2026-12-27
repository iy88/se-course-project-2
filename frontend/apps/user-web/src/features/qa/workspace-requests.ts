import type { QaGenerationOptionsRequest } from "@project2/api-client";
import { api } from "../../api";
import type { QaAttachmentView, QaGenerationAccepted, QaSessionSnapshot } from "./types";
import { markQaPerformance } from "./telemetry";

type QaGenerationRequestBody =
  | {
      requestId: string;
      operation: "ASK";
      options?: QaGenerationOptionsRequest;
      text?: string;
      attachmentIds?: string[];
      base: { tailAnswerVersionId: string | null; historyRevision: string };
    }
  | {
      requestId: string;
      operation: "EDIT";
      options?: QaGenerationOptionsRequest;
      targetMessageId: string;
      text: string;
      attachmentIds?: string[];
    }
  | {
      requestId: string;
      operation: "REGENERATE";
      options?: QaGenerationOptionsRequest;
      targetMessageId: string;
    };

export type ConversationHandle = {
  applySnapshot: (snapshot: QaSessionSnapshot, epoch?: number) => boolean;
  epoch: () => number;
  reload: () => void;
};

export type EditingDraft = {
  messageId: string;
  backupDraft: string;
  backupAttachments: QaAttachmentView[];
};

export function validateDraft(
  text: string,
  editing: EditingDraft | null,
  attachments: QaAttachmentView[],
): string | null {
  const blank = text.trim() === "";
  if (editing) return blank ? "请输入问题内容。" : null;
  if (blank && !attachments.some((item) => item.availability === "AVAILABLE")) {
    return "请输入问题或添加有效附件。";
  }
  return null;
}

export function buildGenerationRequest(
  requestId: string,
  text: string,
  editing: EditingDraft | null,
  attachments: QaAttachmentView[],
  attachmentsTouched: boolean,
  snapshot: QaSessionSnapshot | null,
  options?: QaGenerationOptionsRequest,
): QaGenerationRequestBody {
  if (editing) {
    return {
      requestId,
      operation: "EDIT",
      ...(options ? { options } : {}),
      targetMessageId: editing.messageId,
      text,
      ...(attachmentsTouched
        ? { attachmentIds: attachments.map((attachment) => attachment.attachmentId) }
        : {}),
    };
  }
  const available = attachments.filter((item) => item.availability === "AVAILABLE");
  const base = snapshot
    ? {
        tailAnswerVersionId: snapshot.tailAnswerVersionId,
        historyRevision: snapshot.historyRevision,
      }
    : { tailAnswerVersionId: null, historyRevision: "0" };
  return {
    requestId,
    operation: "ASK",
    ...(options ? { options } : {}),
    ...(text === "" ? {} : { text }),
    ...(available.length === 0
      ? {}
      : { attachmentIds: available.map((attachment) => attachment.attachmentId) }),
    base,
  };
}

export async function acceptAndApply(
  sessionId: string,
  request: QaGenerationRequestBody | Record<string, unknown>,
  conversation: ConversationHandle,
): Promise<QaGenerationAccepted> {
  const requestEpoch = conversation.epoch();
  const accepted = await api.qa.acceptGeneration(sessionId, request);
  markQaPerformance("generation-accepted");
  if (accepted.snapshot) {
    if (!conversation.applySnapshot(accepted.snapshot, requestEpoch)) conversation.reload();
    return accepted;
  }
  try {
    const snapshot = await api.qa.getSession(sessionId);
    if (!conversation.applySnapshot(snapshot, requestEpoch)) conversation.reload();
  } catch {
    if (conversation.epoch() === requestEpoch) conversation.reload();
  }
  return accepted;
}

export function hasInterveningTurn(
  before: QaSessionSnapshot | null,
  request: QaGenerationRequestBody,
  accepted: QaGenerationAccepted,
): boolean {
  const page = accepted.snapshot;
  if (
    request.operation !== "ASK" ||
    accepted.sync !== "REFRESH_REQUIRED" ||
    accepted.requestId !== request.requestId ||
    !before ||
    !page ||
    page.sessionId !== before.sessionId ||
    page.tailAnswerVersionId !== accepted.answerVersionId
  )
    return false;

  // A revision change alone does not prove that the user missed a turn.
  const question = page.messages.at(-2);
  const answer = page.messages.at(-1);
  if (
    question?.role !== "USER" ||
    question.messageId !== accepted.questionVersionId ||
    answer?.role !== "ASSISTANT" ||
    answer.messageId !== accepted.answerVersionId ||
    answer.parentMessageId !== question.messageId
  )
    return false;

  return page.messages
    .slice(0, -2)
    .some(
      (message) =>
        message.role === "USER" && message.parentMessageId === request.base.tailAnswerVersionId,
    );
}

export function copyAnswerText(
  snapshot: QaSessionSnapshot | null,
  messageId: string,
  onSuccess: (message: string) => void,
  onError: (message: string) => void,
) {
  const message = snapshot?.messages.find((item) => item.messageId === messageId);
  if (!message || message.role !== "ASSISTANT") return;
  const text = message.content;
  if (typeof navigator === "undefined" || !navigator.clipboard) {
    onError("当前环境不支持复制。");
    return;
  }
  void navigator.clipboard
    .writeText(text)
    .then(() => onSuccess("已复制回答。"))
    .catch(() => onError("复制失败，请手动选择文本。"));
}
