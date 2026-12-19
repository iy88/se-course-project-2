import { ReadingMarkdown } from "../../components/reading/ReadingMarkdown";

export function QaMarkdown({ markdown }: { markdown: string }) {
  if (!markdown) return null;
  return (
    <div className="qa-markdown">
      <ReadingMarkdown markdown={markdown} references={[]} renderReference={() => null} />
    </div>
  );
}
