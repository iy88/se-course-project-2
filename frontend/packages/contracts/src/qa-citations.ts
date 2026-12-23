const FENCE = /^[ \t]*(\x60{3,}|~{3,})(.*)$/u;
const MARKER = /^[ \t]*\[cite:([1-9][0-9]*(?:,[1-9][0-9]*)*)\][ \t]*$/u;

const SENTENCE = /[。！？.!?][ \t]*(\[cite:[1-9]\d*(?:,[1-9]\d*)*\])[ \t]*$/u;

// Recognize only plain prose. A block quote or literal example must never
// gain a new, top-level citation as a side effect of formatting.
function suffixIndex(line: string): number {
  const trimmed = line.trimStart();
  if (/^(?:[>#|+*-]|\d+[.)]\s)/u.test(trimmed) || /[|\\$\x60]/u.test(line)) return -1;
  return SENTENCE.test(line) ? line.lastIndexOf("[cite:") : -1;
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
  for (const line of content.split(/\r\n|\r|\n/u)) {
    const trimmed = line.trim();
    if (literalBlock(state, line, trimmed)) {
      hasBody = true;
      lines.push(line);
      continue;
    }
    const index = suffixIndex(line);
    const marker = index < 0 ? line : line.slice(index);
    const numbers = markerNumbers(marker);
    if (!numbers) {
      if (trimmed) hasBody = true;
      lines.push(line);
      continue;
    }
    if (index >= 0) hasBody = true;
    const bound = numbers.filter((number) => !allowed || allowed.has(number));
    if (!hasBody || bound.length === 0) {
      lines.push(line);
      continue;
    }
    for (const n of bound) ordinals.add(n);
    if (index >= 0) lines.push(line.slice(0, index).trimEnd());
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
