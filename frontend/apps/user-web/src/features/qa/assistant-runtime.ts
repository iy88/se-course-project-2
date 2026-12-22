import {
  useExternalStoreRuntime,
  type AppendMessage,
  type ExternalStoreAdapter,
  type MessageStatus,
  type ThreadMessageLike,
} from "@assistant-ui/react";
import { useMemo } from "react";
import type { QaAssistantStatus, QaMessage, QaSessionSnapshot } from "./types";

const EMPTY_MESSAGES: readonly QaMessage[] = [];

export function assistantMessageStatus(status: QaAssistantStatus): MessageStatus {
  if (status === "COMPLETED") return { type: "complete", reason: "stop" };
  if (status === "FAILED") return { type: "incomplete", reason: "error" };
  return { type: "running" };
}

/** Maps the authoritative QA snapshot message into an assistant-ui thread message. */
export function toThreadMessageLike(message: QaMessage): ThreadMessageLike {
  const createdAt = new Date(message.createdAt);
  const custom = { qa: message };
  if (message.role === "USER") {
    return {
      id: message.messageId,
      role: "user",
      content: [{ type: "text", text: message.text }],
      createdAt,
      metadata: { custom },
    };
  }
  return {
    id: message.messageId,
    role: "assistant",
    content: [
      ...(message.thinking !== null && message.thinking !== ""
        ? [
            {
              type: "reasoning" as const,
              id: `${message.messageId}-thinking`,
              text: message.thinking,
            },
          ]
        : []),
      ...(message.content !== "" || message.thinking === null || message.thinking === ""
        ? [{ type: "text" as const, id: `${message.messageId}-content`, text: message.content }]
        : []),
    ],
    status: assistantMessageStatus(message.status),
    createdAt,
    metadata: { custom },
  };
}

function appendMessageText(message: AppendMessage): string {
  return message.content
    .flatMap((part) => (part.type === "text" && typeof part.text === "string" ? [part.text] : []))
    .join("\n");
}

export type QaAssistantRuntimeInput = {
  snapshot: QaSessionSnapshot | null;
  generating: boolean;
  loadingSession: boolean;
  archived: boolean;
  readOnly: boolean;
  sending: boolean;
  onSubmitText: (text: string) => void;
};

/**
 * Exposes the QA snapshot store to assistant-ui. The external store stays authoritative for
 * events, versions, SSE, permissions and sending; assistant-ui only renders primitives.
 */
export function useQaAssistantRuntime({
  snapshot,
  generating,
  loadingSession,
  archived,
  readOnly,
  sending,
  onSubmitText,
}: QaAssistantRuntimeInput) {
  const adapter = useMemo<ExternalStoreAdapter<QaMessage>>(
    () => ({
      messages: snapshot?.messages ?? EMPTY_MESSAGES,
      convertMessage: toThreadMessageLike,
      isRunning: generating,
      isLoading: loadingSession,
      isDisabled: archived || readOnly,
      isSendDisabled: sending || generating || archived || readOnly,
      onNew: (message) => {
        const text = appendMessageText(message);
        if (text !== "") onSubmitText(text);
        return Promise.resolve();
      },
    }),
    [snapshot, generating, loadingSession, archived, readOnly, sending, onSubmitText],
  );
  return useExternalStoreRuntime<QaMessage>(adapter);
}
