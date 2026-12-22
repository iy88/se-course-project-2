import { QaMarkdown as SharedQaMarkdown, type QaMarkdownCitation } from "@project2/ui/qa-markdown";
import type { ReactNode } from "react";
import "@project2/ui/qa-markdown.css";

export { parseQaCitationOrdinals, resolveQaCitationOrdinals } from "@project2/api-client";

export function QaMarkdown({
  markdown,
  citations,
  renderCitation,
  variant = "answer",
  className,
}: {
  markdown: string;
  citations?: readonly QaMarkdownCitation[];
  renderCitation?: (citation: QaMarkdownCitation, label: string) => ReactNode;
  variant?: "answer" | "thinking" | "question" | "evidence" | "preview";
  className?: string;
}) {
  if (!markdown) return null;
  return (
    <SharedQaMarkdown
      markdown={markdown}
      {...(citations ? { citations } : {})}
      {...(renderCitation ? { renderCitation } : {})}
      variant={variant}
      {...(className ? { className } : {})}
    />
  );
}
