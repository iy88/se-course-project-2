import { KatexMath } from "./qa-markdown";
import { parseMathInline } from "./qa-markdown-math";
export { parseMathInline } from "./qa-markdown-math";
export { renderKatex } from "./qa-markdown-extensions";
export { KatexMath };
import { Fragment, type ReactNode } from "react";

export type CourseDisplayMode = "IMAGE" | "PDF" | "DOWNLOAD";

export interface CourseMarkdownReference {
  referenceId: string;
  logicalFileId: string;
  displayMode: CourseDisplayMode;
  materialName: string;
}

export interface CourseMarkdownProps {
  markdown: string;
  references: readonly CourseMarkdownReference[];
  renderReference?: (reference: CourseMarkdownReference) => ReactNode;
  className?: string;
}

const materialPattern = /^::material\{ref="([^"]+)"\}$/u;

const displayModeLabels: Record<CourseDisplayMode, string> = {
  IMAGE: "图片",
  PDF: "PDF",
  DOWNLOAD: "下载",
};

export function courseDisplayModeLabel(mode: CourseDisplayMode) {
  return displayModeLabels[mode] ?? "其他展示方式";
}

function safeHref(raw: string): string | undefined {
  const value = raw.trim();
  if (value === "") return undefined;
  if (/^(https?:|mailto:)/iu.test(value)) return value;
  if (value.startsWith("/") && !value.startsWith("//")) return value;
  return undefined;
}

function inlineLink(rest: string, key: string) {
  const match = /^\[([^\]]+)\]\(([^)\s]+)\)/u.exec(rest);
  if (!match) return null;
  const href = safeHref(match[2]);
  const node = href ? (
    <a key={key} href={href} target="_blank" rel="noopener noreferrer">
      {match[1]}
    </a>
  ) : (
    <Fragment key={key}>{match[1]}</Fragment>
  );
  return { length: match[0].length, node };
}

function renderInline(text: string, keyPrefix: string): ReactNode[] {
  const nodes: ReactNode[] = [];
  let index = 0;
  let plain = "";

  const flush = () => {
    if (plain !== "") {
      nodes.push(<Fragment key={`${keyPrefix}-t${nodes.length}`}>{plain}</Fragment>);
      plain = "";
    }
  };

  while (index < text.length) {
    const rest = text.slice(index);
    if (rest.startsWith("\\$")) {
      plain += "$";
      index += 2;
      continue;
    }
    const math = parseMathInline(text, index);
    if (math) {
      flush();
      nodes.push(
        <KatexMath
          key={`${keyPrefix}-math${nodes.length}`}
          display={false}
          expression={math.expression}
        />,
      );
      index = math.end;
      continue;
    }
    if (rest.startsWith("`")) {
      const end = text.indexOf("`", index + 1);
      if (end > index + 1) {
        flush();
        nodes.push(<code key={`${keyPrefix}-c${nodes.length}`}>{text.slice(index + 1, end)}</code>);
        index = end + 1;
        continue;
      }
    }
    if (rest.startsWith("**")) {
      const end = text.indexOf("**", index + 2);
      if (end > index + 2) {
        flush();
        nodes.push(
          <strong key={`${keyPrefix}-b${nodes.length}`}>
            {renderInline(text.slice(index + 2, end), `${keyPrefix}-b${nodes.length}`)}
          </strong>,
        );
        index = end + 2;
        continue;
      }
    }
    if (rest.startsWith("*")) {
      const end = text.indexOf("*", index + 1);
      if (end > index + 1) {
        flush();
        nodes.push(
          <em key={`${keyPrefix}-i${nodes.length}`}>
            {renderInline(text.slice(index + 1, end), `${keyPrefix}-i${nodes.length}`)}
          </em>,
        );
        index = end + 1;
        continue;
      }
    }
    const link = inlineLink(rest, `${keyPrefix}-a${nodes.length}`);
    if (link) {
      flush();
      nodes.push(link.node);
      index += link.length;
      continue;
    }
    plain += text[index];
    index += 1;
  }
  flush();
  return nodes;
}

function DefaultMaterialMarker({ reference }: { reference: CourseMarkdownReference }) {
  return (
    <span className="markdown-material" data-reference-id={reference.referenceId}>
      <strong>资料引用</strong>
      <span>{courseDisplayModeLabel(reference.displayMode)}</span>
      <span className="muted">文件 {reference.logicalFileId.slice(0, 8)}</span>
    </span>
  );
}

function MaterialMarker({
  referenceId,
  references,
  renderReference,
}: {
  referenceId: string;
  references: readonly CourseMarkdownReference[];
  renderReference?: (reference: CourseMarkdownReference) => ReactNode;
}) {
  const reference = references.find((item) => item.referenceId === referenceId);
  if (!reference) {
    return (
      <span className="markdown-missing" role="note">
        未找到资料引用：{referenceId}
      </span>
    );
  }
  return renderReference ? (
    <>{renderReference(reference)}</>
  ) : (
    <DefaultMaterialMarker reference={reference} />
  );
}

function startsBlock(line: string): boolean {
  const trimmed = line.trim();
  return (
    trimmed === "" ||
    trimmed.startsWith("```") ||
    trimmed.startsWith("$$") ||
    materialPattern.test(trimmed) ||
    /^#{1,6}\s+/u.test(trimmed) ||
    /^>\s?/u.test(trimmed) ||
    /^[-*+]\s+/u.test(trimmed) ||
    /^\d+[.)]\s+/u.test(trimmed) ||
    /^---+$/u.test(trimmed)
  );
}

type ParsedBlock = { node: ReactNode; next: number };
type RenderContext = {
  references: readonly CourseMarkdownReference[];
  renderReference?: (reference: CourseMarkdownReference) => ReactNode;
};

function parseFence(lines: string[], index: number, keyIndex: number): ParsedBlock | undefined {
  if (!lines[index].trim().startsWith("```")) return undefined;
  const code: string[] = [];
  let next = index + 1;
  while (next < lines.length && !lines[next].trim().startsWith("```")) {
    code.push(lines[next]);
    next += 1;
  }
  if (next < lines.length) next += 1;
  return {
    node: (
      <pre key={`pre-${keyIndex}`}>
        <code>{code.join("\n")}</code>
      </pre>
    ),
    next,
  };
}

function parseDisplay(lines: string[], index: number, key: number): ParsedBlock | undefined {
  const first = lines[index].trim();
  if (!first.startsWith("$$")) return;
  let next = index + 1;
  let expression = first.slice(2);
  if (!expression.endsWith("$$")) {
    if (expression.trim()) return;
    const parts = [];
    while (next < lines.length && lines[next].trim() !== "$$") {
      if (materialPattern.test(lines[next].trim())) return;
      parts.push(lines[next++]);
    }
    if (next >= lines.length) return;
    next++;
    expression = parts.join("\n");
  } else {
    expression = expression.slice(0, -2);
  }
  if (!expression.trim()) return;
  return { node: <KatexMath key={`math-${key}`} display expression={expression.trim()} />, next };
}

function parseMaterial(
  trimmed: string,
  context: RenderContext,
  index: number,
  keyIndex: number,
): ParsedBlock | undefined {
  const marker = materialPattern.exec(trimmed);
  if (!marker) return undefined;
  return {
    node: (
      <div key={`material-${keyIndex}`} className="markdown-block">
        <MaterialMarker
          referenceId={marker[1]}
          references={context.references}
          renderReference={context.renderReference}
        />
      </div>
    ),
    next: index + 1,
  };
}

function parseHeading(trimmed: string, index: number, keyIndex: number): ParsedBlock | undefined {
  const heading = /^(#{1,6})\s+(.*)$/u.exec(trimmed);
  if (!heading) return undefined;
  const level = Math.min(6, Math.max(3, heading[1].length + 1));
  const Tag = `h${level}` as "h3" | "h4" | "h5" | "h6";
  return {
    node: <Tag key={`heading-${keyIndex}`}>{renderInline(heading[2], `h${keyIndex}`)}</Tag>,
    next: index + 1,
  };
}

function parseHorizontalRule(
  trimmed: string,
  index: number,
  keyIndex: number,
): ParsedBlock | undefined {
  if (!/^---+$/u.test(trimmed)) return undefined;
  return { node: <hr key={`hr-${keyIndex}`} />, next: index + 1 };
}

function parseQuote(lines: string[], index: number, keyIndex: number): ParsedBlock | undefined {
  if (!/^>\s?/u.test(lines[index].trim())) return undefined;
  const quote: string[] = [];
  let next = index;
  while (next < lines.length && /^>\s?/u.test(lines[next].trim())) {
    quote.push(lines[next].trim().replace(/^>\s?/u, ""));
    next += 1;
  }
  return {
    node: (
      <blockquote key={`quote-${keyIndex}`}>
        {renderInline(quote.join(" "), `q${keyIndex}`)}
      </blockquote>
    ),
    next,
  };
}

function parseUnorderedList(
  lines: string[],
  trimmed: string,
  index: number,
  keyIndex: number,
): ParsedBlock | undefined {
  if (!/^[-*+]\s+/u.test(trimmed)) return undefined;
  const items: string[] = [];
  let next = index;
  while (next < lines.length) {
    const match = /^\s*[-*+]\s+(.*)$/u.exec(lines[next]);
    if (!match) break;
    items.push(match[1]);
    next += 1;
  }
  return {
    node: (
      <ul key={`ul-${keyIndex}`}>
        {items.map((item, itemIndex) => (
          <li key={`li-${keyIndex}-${itemIndex}`}>
            {renderInline(item, `ul${keyIndex}-${itemIndex}`)}
          </li>
        ))}
      </ul>
    ),
    next,
  };
}

function parseOrderedList(
  lines: string[],
  trimmed: string,
  index: number,
  keyIndex: number,
): ParsedBlock | undefined {
  if (!/^\d+[.)]\s+/u.test(trimmed)) return undefined;
  const items: string[] = [];
  let next = index;
  while (next < lines.length) {
    const match = /^\s*\d+[.)]\s+(.*)$/u.exec(lines[next]);
    if (!match) break;
    items.push(match[1]);
    next += 1;
  }
  return {
    node: (
      <ol key={`ol-${keyIndex}`}>
        {items.map((item, itemIndex) => (
          <li key={`oli-${keyIndex}-${itemIndex}`}>
            {renderInline(item, `ol${keyIndex}-${itemIndex}`)}
          </li>
        ))}
      </ol>
    ),
    next,
  };
}

function parseParagraph(lines: string[], index: number, keyIndex: number): ParsedBlock {
  const paragraph: string[] = [lines[index].trim()];
  let next = index + 1;
  while (next < lines.length && !startsBlock(lines[next])) {
    paragraph.push(lines[next].trim());
    next += 1;
  }
  return {
    node: <p key={`p-${keyIndex}`}>{renderInline(paragraph.join(" "), `p${keyIndex}`)}</p>,
    next,
  };
}

/**
 * Shared safe Markdown renderer for authoring previews, review details and reading views.
 * Raw HTML stays literal text; material markers only resolve through the explicit references list.
 */
export function CourseMarkdown({
  markdown,
  references,
  renderReference,
  className,
}: CourseMarkdownProps) {
  const lines = markdown.replace(/\r\n?/gu, "\n").split("\n");
  const blocks: ReactNode[] = [];
  const context: RenderContext = { references, ...(renderReference ? { renderReference } : {}) };
  let index = 0;

  while (index < lines.length) {
    const trimmed = lines[index].trim();
    if (trimmed === "") {
      index += 1;
      continue;
    }
    const keyIndex = blocks.length;
    const parsed =
      parseFence(lines, index, keyIndex) ??
      parseDisplay(lines, index, keyIndex) ??
      parseMaterial(trimmed, context, index, keyIndex) ??
      parseHeading(trimmed, index, keyIndex) ??
      parseHorizontalRule(trimmed, index, keyIndex) ??
      parseQuote(lines, index, keyIndex) ??
      parseUnorderedList(lines, trimmed, index, keyIndex) ??
      parseOrderedList(lines, trimmed, index, keyIndex) ??
      parseParagraph(lines, index, keyIndex);
    blocks.push(parsed.node);
    index = parsed.next;
  }

  if (blocks.length === 0) {
    return <p className="muted">暂无正文。</p>;
  }
  return (
    <div className={className ? `markdown-preview ${className}` : "markdown-preview"}>{blocks}</div>
  );
}
