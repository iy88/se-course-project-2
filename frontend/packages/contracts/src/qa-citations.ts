const FENCE = /^[ \t]*(\x60{3,}|~{3,})(.*)$/u;
const MARKER = /^[ \t]*\[cite:([1-9][0-9]*(?:,[1-9][0-9]*)*)\][ \t]*$/u;

/**
 * Returns unique citation ordinals from standalone marker lines in a full
 * answer CONTENT string. Fenced blocks, inline mentions and malformed numbers
 * never activate references, and callers must still intersect with frozen
 * answer citations before authorizing anything.
 */
export function parseQaCitationOrdinals(content: string): number[] {
  const ordinals: number[] = [];
  const seen = new Set<number>();
  let fenceChar: string | null = null;
  let fenceLength = 0;
  for (const line of content.split(/\r\n|\n|\r/u)) {
    const fenceMatch = FENCE.exec(line);
    if (fenceMatch) {
      const marker = fenceMatch[1]!;
      const rest = fenceMatch[2] ?? "";
      if (fenceChar === null) {
        fenceChar = marker[0]!;
        fenceLength = marker.length;
        continue;
      }
      if (marker[0] === fenceChar && marker.length >= fenceLength && rest.trim() === "") {
        fenceChar = null;
        fenceLength = 0;
      }
      continue;
    }
    if (fenceChar !== null) continue;
    const match = MARKER.exec(line);
    if (!match) continue;
    for (const raw of match[1]!.split(",")) {
      const ordinal = Number(raw);
      if (!Number.isSafeInteger(ordinal) || ordinal < 1 || seen.has(ordinal)) continue;
      seen.add(ordinal);
      ordinals.push(ordinal);
    }
  }
  return ordinals;
}

/** Intersects content markers with the server-frozen ordinals of one answer version. */
export function resolveQaCitationOrdinals(
  content: string,
  citations: readonly { ordinal: number }[],
): number[] {
  const allowed = new Set(citations.map((citation) => citation.ordinal));
  return parseQaCitationOrdinals(content).filter((ordinal) => allowed.has(ordinal));
}
