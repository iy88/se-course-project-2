import type { QaCitationView } from "@project2/api-client";

const suffix = /\[cite:([1-9]\d*(?:,[1-9]\d*)*)\][ \t]*$/u;

// Adapt model output for the standalone-marker renderer without changing the
// stored answer, copied text, or the protocol used to authorize references.
export function answerMarkdown(content: string, citations: readonly QaCitationView[]): string {
  if (!citations.length || !content.includes("[cite:")) return content;
  const allowed = new Set(citations.map(({ ordinal }) => ordinal));
  let fence: string | undefined;
  let math = false;
  return content
    .split(/\r\n|\r|\n/u)
    .map((line) => {
      const delimiter = /^[ \t]*(\x60{3,}|~{3,})(.*)$/u.exec(line);
      if (!math && delimiter) {
        const token = delimiter[1]!;
        if (!fence) fence = token;
        else if (token.startsWith(fence) && !delimiter[2]?.trim()) fence = undefined;
        return line;
      }
      if (fence) return line;
      if (line.trim() === "$$") math = !math;
      if (math) return line;
      const match = suffix.exec(line);
      if (!match || !match[1]!.split(",").every((n) => allowed.has(Number(n)))) return line;
      const body = line.slice(0, match.index);
      if (!body.trim() || body.endsWith("\\") || (body.match(/\x60+/gu)?.length ?? 0) % 2)
        return line;
      return body.trimEnd() + "\n" + match[0];
    })
    .join("\n");
}
