import type { ComponentType } from "react";
import type { FeedbackDetail } from "../api";

type Part = { partId: string; kind: string; markdown: string | null; citationIds: string[] };
type Message = { targetType: "question"; text: string } | { targetType: "answer"; parts: Part[] };
type Evidence = { targetId: string; versionId: string; label: string } & (
  | Message
  | {
      targetType: "citation";
      locators: { unitRef: string; start: number | null; end: number | null }[];
    }
);
type Props = {
  detail: FeedbackDetail;
  accountId?: string;
  MessageRenderer?: ComponentType<{ message: Message; readOnly: true }>;
};
function PlainMessage({ message }: { message: Message }) {
  if (message.targetType === "question") return <p>{message.text}</p>;
  return (
    <>
      {message.parts.map((part) => (
        <p key={part.partId}>
          {part.markdown}
          {part.citationIds.map((id) => (
            <small key={id}>〔引用 {id}〕</small>
          ))}
        </p>
      ))}
    </>
  );
}
export function ReadOnlyEvidence({ detail, accountId, MessageRenderer = PlainMessage }: Props) {
  if (
    !accountId ||
    detail.assignee?.id !== accountId ||
    !("evidence" in detail) ||
    !Array.isArray(detail.evidence) ||
    !["answer_error", "citation_issue"].includes(detail.type)
  )
    return null;
  const items: unknown[] = detail.evidence;
  if (!items.every(isEvidence)) return <p role="alert">问答证据不完整，请刷新重试。</p>;
  return (
    <section
      className="feedback-section"
      style={{ overflowWrap: "anywhere", whiteSpace: "pre-wrap" }}
    >
      <h3>问答证据</h3>
      {items.map((item) => (
        <article key={`${item.targetType}:${item.targetId}`}>
          <h4>{item.label}</h4>
          <small>版本 {item.versionId}</small>
          {item.targetType === "citation" ? (
            <>
              <p>引用 {item.targetId}</p>
              {item.locators.map((loc) => (
                <p key={`${loc.unitRef}:${loc.start}:${loc.end}`}>
                  {loc.unitRef} {loc.start ?? "—"} 至 {loc.end ?? "—"}
                </p>
              ))}
            </>
          ) : (
            <MessageRenderer message={item} readOnly />
          )}
        </article>
      ))}
    </section>
  );
}

function isEvidence(value: unknown): value is Evidence {
  if (!value || typeof value !== "object" || !("targetType" in value)) return false;
  switch (value.targetType) {
    case "question":
      return "text" in value && typeof value.text === "string";
    case "answer":
      return (
        "parts" in value &&
        Array.isArray(value.parts) &&
        value.parts.every((part) => Array.isArray(part?.citationIds))
      );
    case "citation":
      return "locators" in value && Array.isArray(value.locators);
    default:
      return false;
  }
}
