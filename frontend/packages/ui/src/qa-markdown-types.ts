import type { ReactNode } from "react";

export type QaMarkdownCitation = {
  citationId: string;
  ordinal: number;
  titleSnapshot?: string;
};

export type QaMarkdownProps = {
  markdown: string;
  citations?: readonly QaMarkdownCitation[];
  renderCitation?: (citation: QaMarkdownCitation, label: string) => ReactNode;
  className?: string;
  variant?: "answer" | "thinking" | "question" | "evidence" | "preview";
};
