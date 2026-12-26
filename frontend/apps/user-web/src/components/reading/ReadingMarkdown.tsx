import { useMemo, type ReactNode } from "react";
import ReactMarkdown, { type Components } from "react-markdown";
import remarkMath from "remark-math";
import { KatexMath } from "@project2/ui/course-markdown";
import remarkGfm from "remark-gfm";
import type { MarkdownDisplayProps } from "../../reading/types";
import type { SectionMaterialReference } from "../../reading/api";

const materialMarker = /^ {0,3}::material\{ref="([^"]+)"\}\s*$/u;

const hiddenMarkdownElements = ["img", "iframe", "script", "style", "object", "embed"];

function safeUrlTransform(url: string): string {
  try {
    const parsed = new URL(url);
    return parsed.protocol === "http:" || parsed.protocol === "https:" ? parsed.href : "";
  } catch {
    return "";
  }
}

const markdownComponents: Components = {
  pre: ({ node, children }) => {
    const code = node?.children[0];
    if (
      code?.type === "element" &&
      code.tagName === "code" &&
      String(code.properties.className).includes("math-display")
    ) {
      const text = code.children[0];
      if (text?.type === "text") return <KatexMath display expression={text.value.trim()} />;
    }
    return <pre>{children}</pre>;
  },
  code: ({ children, className }) =>
    className?.includes("math-inline") ? (
      <KatexMath display={false} expression={String(children)} />
    ) : (
      <code className={className}>{children}</code>
    ),
  a: ({ href, children }) => {
    if (!href || safeUrlTransform(href) === "") {
      return <span>{children}</span>;
    }
    return (
      <a href={href} target="_blank" rel="noopener noreferrer nofollow">
        {children}
      </a>
    );
  },
};

type Segment =
  | { kind: "markdown"; markdown: string }
  | { kind: "reference"; reference: SectionMaterialReference }
  | { kind: "missing"; referenceId: string };

type Fence = { marker: string; length: number };

function openingFence(match: RegExpExecArray | null): Fence | undefined {
  return match === null ? undefined : { marker: match[1][0], length: match[1].length };
}

function closesFence(fence: Fence, match: RegExpExecArray | null): boolean {
  if (match === null) return false;
  const candidate = match[1];
  return (
    candidate[0] === fence.marker && candidate.length >= fence.length && match[2].trim() === ""
  );
}

function splitMarkdown(markdown: string, references: readonly SectionMaterialReference[]) {
  const referencesById = new Map(references.map((reference) => [reference.referenceId, reference]));
  const segments: Segment[] = [];
  let buffer: string[] = [];
  let fence: Fence | undefined;

  const flushMarkdown = () => {
    if (buffer.length === 0) return;
    const text = buffer.join("\n");
    if (text.trim().length > 0) segments.push({ kind: "markdown", markdown: text });
    buffer = [];
  };

  const pushReference = (referenceId: string) => {
    flushMarkdown();
    const reference = referencesById.get(referenceId);
    if (reference) {
      segments.push({ kind: "reference", reference });
    } else {
      segments.push({ kind: "missing", referenceId });
    }
  };

  for (const line of markdown.split(/\r?\n/u)) {
    const single = /^\s*\$\$(.+)\$\$\s*$/u.exec(line);
    if (!fence && single) {
      buffer.push("$$", single[1], "$$");
      continue;
    }
    const fenceMatch = /^ {0,3}(`{3,}|~{3,})(.*)$/u.exec(line);
    if (fence !== undefined) {
      if (closesFence(fence, fenceMatch)) fence = undefined;
      buffer.push(line);
      continue;
    }
    const opened = openingFence(fenceMatch);
    if (opened !== undefined) {
      fence = opened;
      buffer.push(line);
      continue;
    }
    const marker = materialMarker.exec(line);
    if (marker) {
      pushReference(marker[1]);
      continue;
    }
    buffer.push(line);
  }
  flushMarkdown();
  return segments;
}

/**
 * Safe Markdown for section bodies and previews: raw HTML is skipped, images and embedded
 * elements are not rendered, links only navigate to explicit HTTP(S) URLs with an isolated opener,
 * and controlled `::material{ref="..."}` blocks delegate their content to the host renderer.
 */
export function ReadingMarkdown({
  markdown,
  references,
  renderReference,
}: MarkdownDisplayProps<ReactNode>) {
  const segments = useMemo(() => splitMarkdown(markdown, references), [markdown, references]);

  return (
    <div className="reading-markdown">
      {segments.map((segment, index) => {
        if (segment.kind === "markdown") {
          return (
            <ReactMarkdown
              key={`markdown-${index}`}
              skipHtml
              remarkPlugins={[remarkGfm, remarkMath]}
              disallowedElements={hiddenMarkdownElements}
              urlTransform={safeUrlTransform}
              components={markdownComponents}
            >
              {segment.markdown}
            </ReactMarkdown>
          );
        }
        if (segment.kind === "missing") {
          return (
            <div
              key={`missing-${segment.referenceId}-${index}`}
              className="reading-reference-card is-unavailable"
              role="alert"
            >
              <p>引用的资料暂不可用。</p>
            </div>
          );
        }
        return (
          <div
            key={`reference-${segment.reference.referenceId}-${index}`}
            className="reading-reference-slot"
          >
            {renderReference(segment.reference)}
          </div>
        );
      })}
    </div>
  );
}
