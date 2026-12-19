import type { ReactNode } from "react";
import { CourseMarkdown, type CourseMarkdownReference } from "@project2/ui/course-markdown";
import type { SectionMaterialReference } from "./api";

export function MarkdownPreview({
  markdown,
  references,
  renderReference,
}: {
  markdown: string;
  references: SectionMaterialReference[];
  renderReference?: (reference: CourseMarkdownReference) => ReactNode;
}) {
  return (
    <CourseMarkdown markdown={markdown} references={references} renderReference={renderReference} />
  );
}
