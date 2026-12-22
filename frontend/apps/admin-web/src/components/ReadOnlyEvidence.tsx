import { QaMarkdown } from "@project2/ui/qa-markdown";
import "@project2/ui/qa-markdown.css";
import type { FeedbackDetail } from "../api";

type EvidenceItem = {
  versionId: string;
  targetType: string;
  targetId: string;
  label: string;
  fileId: string | null;
  relatedMaterials?: { materialId: string; materialVersionId: string }[];
  questionVersionId?: string | null;
  answerVersionId?: string | null;
  citationId?: string | null;
  text?: string | null;
};

function isEvidenceItem(value: unknown): value is EvidenceItem {
  if (typeof value !== "object" || value === null) return false;
  const item = value as Partial<EvidenceItem>;
  return (
    typeof item.versionId === "string" &&
    typeof item.targetType === "string" &&
    typeof item.targetId === "string" &&
    typeof item.label === "string"
  );
}

function EvidenceBody({ item }: { item: EvidenceItem }) {
  if (item.targetType === "question" || item.targetType === "answer") {
    if (typeof item.text !== "string" || item.text === "") {
      return <p className="panel-hint">当前投影不包含该原文。</p>;
    }
    return (
      <div className="qa-evidence-content">
        <QaMarkdown markdown={item.text} variant="evidence" citations={[]} />
      </div>
    );
  }
  if (item.targetType === "citation") {
    return (
      <p className="qa-evidence-citation">
        引用资料
        {item.relatedMaterials && item.relatedMaterials.length > 0
          ? ` · ${item.relatedMaterials.length} 项关联资料`
          : ""}
      </p>
    );
  }
  return null;
}

/**
 * Restricted read-only feedback evidence. Only the server projection is rendered; original
 * THINKING, planning output, full model context and unrelated citations are never present.
 */
export function ReadOnlyEvidence({
  detail,
  accountId,
}: {
  detail: FeedbackDetail;
  accountId?: string;
}) {
  if (!accountId || detail.assignee?.id !== accountId) return null;
  if (!("evidence" in detail) || !Array.isArray(detail.evidence)) return null;
  if (!["answer_error", "citation_issue"].includes(detail.type)) return null;
  const raw = detail.evidence as unknown[];
  if (raw.length === 0) return null;
  if (!raw.every(isEvidenceItem)) {
    return (
      <section className="feedback-section qa-evidence" aria-label="问答证据">
        <h3>问答证据</h3>
        <p role="alert">问答证据不完整，请刷新重试。</p>
      </section>
    );
  }
  const items = raw as EvidenceItem[];
  return (
    <section className="feedback-section qa-evidence" aria-label="问答证据">
      <h3>问答证据</h3>
      {items.map((item) => (
        <article
          key={`${item.targetType}:${item.targetId}`}
          className="qa-evidence-item"
          data-evidence-type={item.targetType}
        >
          <h4>{item.label || "证据"}</h4>
          <small>版本 {item.versionId}</small>
          <EvidenceBody item={item} />
        </article>
      ))}
    </section>
  );
}
