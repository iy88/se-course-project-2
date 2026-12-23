import { fromMarkdown } from "mdast-util-from-markdown";
import { gfmTableFromMarkdown } from "mdast-util-gfm-table";
import { gfmTable } from "micromark-extension-gfm-table";

const FENCE = /^[ \t]*(\x60{3,}|~{3,})(.*)$/u;
const MARKER = /^[ \t]*\[cite:([1-9][0-9]*(?:,[1-9][0-9]*)*)\][ \t]*$/u;

const TERMINATOR = /([。！？.!?])[ \t]*$/u;

// A continuation can belong to a quote or list even without a prefix.
// Only direct text of a top-level paragraph can carry a sentence citation.
function topLevelText(source: string) {
  if (!source.includes("[cite:")) return new Uint8Array(0);
  const prose = new Uint8Array(source.length);
  const document = fromMarkdown(source, {
    extensions: [gfmTable()],
    mdastExtensions: [gfmTableFromMarkdown()],
  });
  for (const block of document.children) {
    if (block.type !== "paragraph") continue;
    for (const inline of block.children) {
      if (inline.type !== "text") continue;
      const start = inline.position?.start.offset;
      const end = inline.position?.end.offset;
      if (start !== undefined && end !== undefined) prose.fill(1, start, end);
    }
  }
  return prose;
}

// Only split off a citation at the end of plain prose. Keep the punctuation
// in the rendered paragraph without changing the saved or copied answer.
function sentenceSuffix(line: string, prose: Uint8Array, offset: number) {
  const index = line.lastIndexOf("[cite:");
  if (index <= 0 || !prose[offset + index]) return;
  const body = line.slice(0, index).trimEnd();
  if (!body || /^(?:[>#|+*-]|\d+[.)]\s)/u.test(line.trimStart()) || /[|\\$\x60]/u.test(body))
    return;
  const marker = line.slice(index);
  const punctuation = TERMINATOR.exec(marker);
  if (punctuation) {
    if (body.includes("[cite:") || /^(?: {4}| {0,3}\t)/u.test(line)) return;
    return { body: body + punctuation[1], marker: marker.slice(0, punctuation.index) };
  }
  if (TERMINATOR.test(body)) return { body, marker };
}

function markerNumbers(line: string) {
  const match = MARKER.exec(line);
  if (!match) return null;
  const numbers = match[1]!.split(",").map(Number);
  return numbers.every((number) => number <= 2147483647) ? numbers : null;
}

type LiteralState = { math: boolean; fence: string | undefined };

function literalBlock(state: LiteralState, line: string, trimmed: string) {
  if (!state.fence && (state.math || trimmed.startsWith("$$"))) {
    state.math = state.math
      ? !trimmed.endsWith("$$")
      : trimmed.length === 2 || !trimmed.endsWith("$$");
    return true;
  }
  const delimiter = FENCE.exec(line);
  if (!state.fence && !delimiter) return false;
  const token = delimiter?.[1];
  if (!state.fence) state.fence = token;
  else if (token?.startsWith(state.fence) && !delimiter?.[2]?.trim()) state.fence = undefined;
  return true;
}

/** Citation positions are per occurrence. A later valid marker never enables a leading example. */
export function qaCitationProjection(content: string, citations?: readonly { ordinal: number }[]) {
  const allowed = citations && new Set(citations.map((item) => item.ordinal));
  const ordinals = new Set<number>();
  const lines: string[] = [];
  const markerLines = new Set<number>();
  const state: LiteralState = { math: false, fence: undefined };
  let hasBody = false;
  const source = content.replace(/\r\n?/gu, "\n");
  const prose = topLevelText(source);
  let offset = 0;
  for (const line of source.split("\n")) {
    const start = offset;
    offset += line.length + 1;
    const trimmed = line.trim();
    if (literalBlock(state, line, trimmed)) {
      hasBody = true;
      lines.push(line);
      continue;
    }
    const suffix = sentenceSuffix(line, prose, start);
    const marker = suffix?.marker ?? line;
    const numbers = markerNumbers(marker);
    if (!numbers) {
      if (trimmed) hasBody = true;
      lines.push(line);
      continue;
    }
    if (suffix) hasBody = true;
    const bound = numbers.filter((number) => !allowed || allowed.has(number));
    if (!hasBody || bound.length === 0) {
      lines.push(line);
      continue;
    }
    for (const n of bound) ordinals.add(n);
    if (suffix) lines.push(suffix.body);
    markerLines.add(lines.length);
    lines.push(marker);
  }
  return { lines, markerLines, ordinals: [...ordinals] };
}

export function parseQaCitationOrdinals(content: string): number[] {
  return qaCitationProjection(content).ordinals;
}

export function resolveQaCitationOrdinals(
  content: string,
  citations: readonly { ordinal: number }[],
): number[] {
  return qaCitationProjection(content, citations).ordinals;
}
