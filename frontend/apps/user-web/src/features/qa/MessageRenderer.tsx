import { AssistantMessageRenderer } from "./AssistantMessage";
import type { MessageRendererProps } from "./message-types";
import { UserMessageRenderer } from "./UserMessage";

export type { MessageRendererProps } from "./message-types";

export function MessageRenderer(props: MessageRendererProps) {
  if (props.message.role === "USER") {
    return <UserMessageRenderer {...props} message={props.message} />;
  }
  return <AssistantMessageRenderer {...props} message={props.message} />;
}
