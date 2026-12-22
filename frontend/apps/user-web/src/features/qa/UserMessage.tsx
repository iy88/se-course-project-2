import { MessagePrimitive } from "@assistant-ui/react";
import { EditIcon, TrashIcon } from "./icons";
import { BranchNavigation, QaIconButton } from "./message-components";
import { useQaMessageView, useThreadQaMessage } from "./QaMessageContext";
import { qaApi } from "./api";
import type { QaAttachmentView } from "./types";

export function QaUserThreadMessage() {
  const message = useThreadQaMessage();
  const view = useQaMessageView();
  if (!message || message.role !== "USER" || !view) return null;
  const siblings = view.siblings.get(message.messageId);
  const AttachmentCard = view.AttachmentCard;
  const attachments = message.attachments ?? [];
  const actionsVisible =
    !view.archived && (view.onEdit !== undefined || view.onDelete !== undefined);
  return (
    <MessagePrimitive.Root className="qa-message qa-message-user">
      <div className="qa-user-bubble">
        <p className="qa-user-text">{message.text}</p>
        {attachments.length > 0 ? (
          <ul className="qa-message-attachments" aria-label="消息附件">
            {attachments.map((attachment: QaAttachmentView) => (
              <li key={attachment.attachmentId}>
                <AttachmentCard
                  sessionId={view.sessionId}
                  attachment={attachment}
                  onOpen={
                    attachment.availability === "AVAILABLE" && view.sessionId
                      ? (item) => void qaApi.openAttachment(view.sessionId ?? "", item.attachmentId)
                      : undefined
                  }
                />
              </li>
            ))}
          </ul>
        ) : null}
      </div>
      {actionsVisible || siblings ? (
        <div className="qa-message-footer qa-message-footer-end">
          {actionsVisible ? (
            <div className="qa-message-actions">
              {view.onEdit ? (
                <QaIconButton
                  label="编辑"
                  title="编辑问题"
                  disabled={view.busy}
                  onClick={() => view.onEdit?.(message)}
                >
                  <EditIcon />
                </QaIconButton>
              ) : null}
              {view.onDelete ? (
                <QaIconButton
                  label="删除"
                  title="删除提问"
                  disabled={view.busy}
                  onClick={() => view.onDelete?.(message)}
                >
                  <TrashIcon />
                </QaIconButton>
              ) : null}
            </div>
          ) : null}
          {siblings ? (
            <BranchNavigation
              messageId={message.messageId}
              siblings={siblings}
              disabled={view.busy || view.archived}
              onActivateAnswer={view.onActivateAnswer}
            />
          ) : null}
        </div>
      ) : null}
    </MessagePrimitive.Root>
  );
}
