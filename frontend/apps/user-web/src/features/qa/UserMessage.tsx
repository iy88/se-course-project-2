import { MessagePrimitive } from "@assistant-ui/react";
import { QaMarkdown } from "./markdown";
import { EditIcon, TrashIcon } from "./icons";
import { BranchNavigation, QaIconButton } from "./message-components";
import { useQaMessageView, useThreadQaMessage, type QaMessageViewValue } from "./QaMessageContext";
import type { QaAttachmentView, QaUserMessage } from "./types";

function UserMessageActions({
  message,
  view,
}: {
  message: QaUserMessage;
  view: QaMessageViewValue;
}) {
  return (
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
  );
}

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
        {message.text !== "" ? (
          <div className="qa-user-text">
            <QaMarkdown markdown={message.text} variant="question" citations={[]} />
          </div>
        ) : null}
        {attachments.length > 0 ? (
          <ul className="qa-message-attachments" aria-label="消息附件">
            {attachments.map((attachment: QaAttachmentView) => (
              <li key={attachment.attachmentId}>
                <AttachmentCard sessionId={view.sessionId} attachment={attachment} />
              </li>
            ))}
          </ul>
        ) : null}
      </div>
      {actionsVisible || siblings ? (
        <div className="qa-message-footer qa-message-footer-end">
          {actionsVisible ? <UserMessageActions message={message} view={view} /> : null}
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
