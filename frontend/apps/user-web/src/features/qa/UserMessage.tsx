import { qaApi } from "./api";
import { DefaultAttachmentCard } from "./AttachmentCard";
import type { MessageRendererProps } from "./message-types";
import { UserMessageMeta } from "./message-components";
import type { QaAttachmentView, QaUserMessage } from "./types";

function UserAttachments({
  sessionId,
  attachments,
  onOpenAttachment,
  AttachmentCard,
}: {
  sessionId: string | null;
  attachments: QaAttachmentView[];
  onOpenAttachment?: (attachment: QaAttachmentView) => void;
  AttachmentCard: NonNullable<NonNullable<MessageRendererProps["components"]>["AttachmentCard"]>;
}) {
  if (attachments.length === 0) return null;
  return (
    <ul className="qa-message-attachments" aria-label="消息附件">
      {attachments.map((attachment) => (
        <li key={attachment.attachmentId}>
          <AttachmentCard
            sessionId={sessionId}
            attachment={attachment}
            onOpen={
              onOpenAttachment ??
              (attachment.availability === "AVAILABLE" && sessionId
                ? (item) => void qaApi.openAttachment(sessionId, item.attachmentId)
                : undefined)
            }
          />
        </li>
      ))}
    </ul>
  );
}

export function UserMessageRenderer({
  sessionId,
  message,
  readOnly,
  busy,
  archived,
  siblings,
  onEdit,
  onDelete,
  onActivateAnswer,
  onOpenAttachment,
  components,
}: MessageRendererProps & { message: QaUserMessage }) {
  const AttachmentCard = components?.AttachmentCard ?? DefaultAttachmentCard;
  return (
    <article className="qa-message qa-message-user" data-message-id={message.messageId}>
      <div className="qa-user-bubble">
        <p className="qa-user-text">{message.text}</p>
        <UserAttachments
          sessionId={sessionId}
          attachments={message.attachments}
          onOpenAttachment={onOpenAttachment}
          AttachmentCard={AttachmentCard}
        />
      </div>
      <UserMessageMeta
        message={message}
        readOnly={readOnly}
        archived={archived}
        busy={busy}
        siblings={siblings}
        onEdit={onEdit}
        onDelete={onDelete}
        onActivateAnswer={onActivateAnswer}
      />
    </article>
  );
}
