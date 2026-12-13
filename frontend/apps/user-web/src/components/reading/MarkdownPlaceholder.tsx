import { useState } from "react";
import { materialLabel } from "../../reading/labels";
import type { MarkdownDisplayProps } from "../../reading/types";

/**
 * Placeholder for the safe Markdown renderer owned by slice 01. It shows the body as plain text:
 * no HTML or Markdown parsing, no resource requests and no signing. Reference cards only report
 * that the material cannot be opened yet, so an optimistic cache hit never touches the network.
 */
export function MarkdownPlaceholder({
  markdown,
  references,
  renderReference,
}: MarkdownDisplayProps) {
  const [notice, setNotice] = useState<string | null>(null);

  return (
    <div className="markdown-placeholder">
      <pre className="reading-body-text">{markdown}</pre>
      {references.length > 0 ? (
        <ul className="reading-references" aria-label="本节资料">
          {references.map((reference) => (
            <li key={reference.referenceId} className="reading-reference-card">
              <button
                type="button"
                className="reading-reference-open"
                aria-label={`打开资料（${materialLabel(reference.displayMode)}）`}
                onClick={() => setNotice("资料加载中，暂不可用。")}
              >
                {renderReference(reference)}
              </button>
            </li>
          ))}
        </ul>
      ) : null}
      {notice ? (
        <p className="notice" role="status">
          {notice}
        </p>
      ) : null}
    </div>
  );
}
