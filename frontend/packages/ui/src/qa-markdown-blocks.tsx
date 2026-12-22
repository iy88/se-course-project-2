import { Fragment, type ReactNode } from "react";
import { renderInline } from "./qa-markdown-inline";
import { citationLine, orderedItem, tableSeparator, unorderedItem } from "./qa-markdown-patterns";
import { bracesBalanced } from "./qa-markdown-math";
import { parseCitationBlock, type CitationRenderOptions } from "./qa-markdown-citations";
import { parseTableBlock } from "./qa-markdown-table";

export type MarkdownRenderers = {
  renderMath: (expression: string, display: boolean, key: string) => ReactNode;
  renderCode: (code: string, language: string) => ReactNode;
  renderMermaid: (source: string) => ReactNode;
  renderUnclosedCode: (text: string) => ReactNode;
};

export type BlockRenderOptions = CitationRenderOptions & {
  renderers: MarkdownRenderers;
};

type BlockResult = {
  node: ReactNode;
  nextIndex: number;
  stop?: boolean;
};

function renderInlineText(
  text: string,
  keyPrefix: string,
  options: BlockRenderOptions,
): ReactNode[] {
  return renderInline(text, keyPrefix, (expression, key) =>
    options.renderers.renderMath(expression, false, key),
  );
}

function isBlockStart(line: string): boolean {
  const trimmed = line.trim();
  return (
    trimmed === "" ||
    /^ {0,3}(?:`{3,}|~{3,})/u.test(line) ||
    trimmed.startsWith("$$") ||
    /^#{1,6}\s+/u.test(trimmed) ||
    /^>\s?/u.test(trimmed) ||
    /^[-*+]\s+/u.test(trimmed) ||
    /^\d+[.)]\s+/u.test(trimmed) ||
    /^([-*_])(?:\s*\1){2,}\s*$/u.test(trimmed) ||
    citationLine.test(line)
  );
}

type FenceOpening = {
  marker: string;
  char: string;
  language: string;
};

function parseFenceOpening(line: string): FenceOpening | null {
  const fenceMatch = /^ {0,3}(`{3,}|~{3,})(.*)$/u.exec(line);
  if (!fenceMatch) return null;
  const marker = fenceMatch[1] ?? "```";
  const char = marker[0] ?? "`";
  const language = (fenceMatch[2] ?? "").trim().split(/\s+/u)[0] ?? "";
  return { marker, char, language };
}

function parseFenceBlock(
  lines: string[],
  index: number,
  options: BlockRenderOptions,
): BlockResult | null {
  const line = lines[index] ?? "";
  const opening = parseFenceOpening(line);
  if (!opening) return null;
  const { marker, char, language } = opening;
  const closing = new RegExp(`^ {0,3}${char === "`" ? "`" : "~"}{${marker.length},}\\s*$`, "u");
  const code: string[] = [];
  let cursor = index + 1;
  let closed = false;
  while (cursor < lines.length) {
    if (closing.test(lines[cursor] ?? "")) {
      closed = true;
      break;
    }
    code.push(lines[cursor] ?? "");
    cursor += 1;
  }
  if (!closed) {
    return {
      node: options.renderers.renderUnclosedCode([line, ...code].join("\n")),
      nextIndex: lines.length,
      stop: true,
    };
  }
  const content = code.join("\n");
  const node =
    language.toLowerCase() === "mermaid"
      ? options.renderers.renderMermaid(content)
      : options.renderers.renderCode(content, language);
  return { node, nextIndex: cursor + 1 };
}

function singleLineDisplayMath(trimmed: string): string | null {
  if (trimmed.length <= 2 || !trimmed.endsWith("$$") || trimmed === "$$") return null;
  const expression = trimmed.slice(2, -2);
  return expression.trim() !== "" && bracesBalanced(expression) ? expression : null;
}

function collectDisplayMath(lines: string[], index: number, first: string) {
  const blockLines = [first];
  let cursor = index + 1;
  while (cursor < lines.length) {
    const next = lines[cursor] ?? "";
    if (next.trim() === "$$") {
      return { blockLines, cursor: cursor + 1, closed: true };
    }
    blockLines.push(next);
    cursor += 1;
  }
  return { blockLines, cursor, closed: false };
}

function parseDisplayMathBlock(
  lines: string[],
  index: number,
  keyPrefix: string,
  blockIndex: number,
  options: BlockRenderOptions,
): BlockResult | null {
  const trimmed = (lines[index] ?? "").trim();
  if (!trimmed.startsWith("$$")) return null;
  const single = singleLineDisplayMath(trimmed);
  if (single !== null) {
    return {
      node: options.renderers.renderMath(single, true, `${keyPrefix}-math-${blockIndex}`),
      nextIndex: index + 1,
    };
  }
  const { blockLines, cursor, closed } = collectDisplayMath(lines, index, trimmed);
  if (closed) {
    const expression = blockLines.slice(1).join("\n").trim();
    if (expression !== "" && bracesBalanced(expression)) {
      return {
        node: options.renderers.renderMath(expression, true, `${keyPrefix}-math-${blockIndex}`),
        nextIndex: cursor,
      };
    }
  }
  return {
    node: <p className="qa-markdown-raw">{blockLines.join("\n")}</p>,
    nextIndex: cursor,
  };
}

function parseHeadingBlock(
  line: string,
  index: number,
  keyPrefix: string,
  blockIndex: number,
  options: BlockRenderOptions,
): BlockResult | null {
  const heading = /^(#{1,6})\s+(.*)$/u.exec(line.trim());
  if (!heading) return null;
  const level = Math.min(6, Math.max(1, (heading[1] ?? "#").length));
  const Tag = `h${level}` as "h1" | "h2" | "h3" | "h4" | "h5" | "h6";
  return {
    node: <Tag>{renderInlineText(heading[2] ?? "", `${keyPrefix}-h${blockIndex}`, options)}</Tag>,
    nextIndex: index + 1,
  };
}

function parseHorizontalRuleBlock(line: string, index: number): BlockResult | null {
  if (!/^([-*_])(?:\s*\1){2,}\s*$/u.test(line.trim())) return null;
  return { node: <hr />, nextIndex: index + 1 };
}

function parseQuoteBlock(
  lines: string[],
  index: number,
  keyPrefix: string,
  blockIndex: number,
  options: BlockRenderOptions,
): BlockResult | null {
  if (!/^>\s?/u.test((lines[index] ?? "").trim())) return null;
  const quote: string[] = [];
  let cursor = index;
  while (cursor < lines.length && /^>\s?/u.test((lines[cursor] ?? "").trim())) {
    quote.push((lines[cursor] ?? "").trim().replace(/^>\s?/u, ""));
    cursor += 1;
  }
  const node = (
    <blockquote>
      {renderBlocks(quote, `${keyPrefix}-q${blockIndex}`, { ...options, allowCitations: false })}
    </blockquote>
  );
  return { node, nextIndex: cursor };
}

function parseListItem(
  item: string,
  index: number,
  keyPrefix: string,
  blockIndex: number,
  options: BlockRenderOptions,
): ReactNode {
  const task = /^\[( |x|X)\]\s+(.*)$/u.exec(item);
  const body = task ? (task[2] ?? "") : item;
  return (
    <li key={index}>
      {task ? (
        <span className="qa-task-box">{task[1]?.toLowerCase() === "x" ? "☑" : "☐"} </span>
      ) : null}
      {renderInlineText(body, `${keyPrefix}-li${blockIndex}-${index}`, options)}
    </li>
  );
}

function parseListBlock(
  lines: string[],
  index: number,
  keyPrefix: string,
  blockIndex: number,
  options: BlockRenderOptions,
): BlockResult | null {
  const line = lines[index] ?? "";
  if (!unorderedItem.test(line) && !orderedItem.test(line)) return null;
  const ordered = orderedItem.test(line);
  const pattern = ordered ? orderedItem : unorderedItem;
  const items: string[] = [];
  let cursor = index;
  while (cursor < lines.length) {
    const match = pattern.exec(lines[cursor] ?? "");
    if (!match) break;
    items.push(match[1] ?? "");
    cursor += 1;
  }
  const listItems = items.map((item, itemIndex) =>
    parseListItem(item, itemIndex, keyPrefix, blockIndex, options),
  );
  return {
    node: ordered ? <ol>{listItems}</ol> : <ul>{listItems}</ul>,
    nextIndex: cursor,
  };
}

function parseParagraphBlock(
  lines: string[],
  index: number,
  keyPrefix: string,
  blockIndex: number,
  options: BlockRenderOptions,
): BlockResult {
  const line = lines[index] ?? "";
  const paragraph: string[] = [line];
  let cursor = index + 1;
  while (cursor < lines.length) {
    const candidate = lines[cursor] ?? "";
    if (isBlockStart(candidate)) break;
    if (candidate.includes("|") && tableSeparator.test(lines[cursor + 1] ?? "")) break;
    paragraph.push(candidate);
    cursor += 1;
  }
  return {
    node: <p>{renderInlineText(paragraph.join("\n"), `${keyPrefix}-p${blockIndex}`, options)}</p>,
    nextIndex: cursor,
  };
}

function parseNextBlock(
  lines: string[],
  index: number,
  keyPrefix: string,
  blockIndex: number,
  options: BlockRenderOptions,
): BlockResult {
  const line = lines[index] ?? "";
  return (
    parseFenceBlock(lines, index, options) ??
    parseDisplayMathBlock(lines, index, keyPrefix, blockIndex, options) ??
    parseCitationBlock(line, index, options) ??
    parseHeadingBlock(line, index, keyPrefix, blockIndex, options) ??
    parseHorizontalRuleBlock(line, index) ??
    parseQuoteBlock(lines, index, keyPrefix, blockIndex, options) ??
    parseListBlock(lines, index, keyPrefix, blockIndex, options) ??
    parseTableBlock(lines, index, keyPrefix, blockIndex, (text, prefix) =>
      renderInlineText(text, prefix, options),
    ) ??
    parseParagraphBlock(lines, index, keyPrefix, blockIndex, options)
  );
}

export function renderBlocks(
  lines: string[],
  keyPrefix: string,
  options: BlockRenderOptions,
): ReactNode[] {
  const blocks: ReactNode[] = [];
  const push = (node: ReactNode) => {
    blocks.push(<Fragment key={`${keyPrefix}-b${blocks.length}`}>{node}</Fragment>);
  };
  let index = 0;
  while (index < lines.length) {
    const line = lines[index] ?? "";
    if (line.trim() === "") {
      index += 1;
      continue;
    }
    const result = parseNextBlock(lines, index, keyPrefix, blocks.length, options);
    push(result.node);
    index = result.nextIndex;
    if (result.stop) break;
  }
  return blocks;
}
