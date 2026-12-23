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

function scan(content: string, marker: (line: string) => void, allowed?: ReadonlySet<number>) {
  let fence: string | undefined;
  let math = false;
  return content
    .split(/\r\n|\r|\n/u)
    .map((line) => {
      const trimmed = line.trim();
      if (!fence && (math || trimmed.startsWith("$$"))) {
        math = math ? !trimmed.endsWith("$$") : trimmed.length === 2 || !trimmed.endsWith("$$");
        return line;
      }
      const delimiter = FENCE.exec(line);
      if (delimiter) {
        const token = delimiter[1]!;
        if (!fence) fence = token;
        else if (token.startsWith(fence) && !delimiter[2]?.trim()) fence = undefined;
        return line;
      }
      if (fence) return line;
      const index = suffixIndex(line);
      if (index < 0) {
        marker(line);
        return line;
      }
      const suffix = line.slice(index);
      const match = MARKER.exec(suffix);
      if (!match || (allowed && !match[1]!.split(",").some((raw) => allowed.has(Number(raw)))))
        return line;
      marker(suffix);
      return line.slice(0, index).trimEnd() + "\n" + suffix;
    })
    .join("\n");
}

/** Display only, never replace stored answer text or authorize an unbound source. */
export function qaCitationMarkdown(
  content: string,
  citations: readonly { ordinal: number }[],
): string {
  if (!citations.length || !content.includes("[cite:")) return content;
  return scan(content, () => {}, new Set(citations.map((item) => item.ordinal)));
}

export function parseQaCitationOrdinals(content: string): number[] {
  const ordinals: number[] = [];
  const seen = new Set<number>();
  scan(content, (line) => {
    const match = MARKER.exec(line);
    if (!match) return;
    for (const raw of match[1]!.split(",")) {
      const ordinal = Number(raw);
      if (!Number.isSafeInteger(ordinal) || ordinal < 1 || seen.has(ordinal)) continue;
      seen.add(ordinal);
      ordinals.push(ordinal);
    }
  });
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
