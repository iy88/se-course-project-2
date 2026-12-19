import type { JSONContent } from "@tiptap/core";

const materialLinePattern = /^ {0,3}::material\{ref="([^"]+)"\}[ \t]*(?:\r?\n|$)/u;
const materialStartPattern = /^ {0,3}::material\{ref="[^"]+"\}[ \t]*(?:\r?\n|$)/mu;

export function findMaterialTokenStart(src: string): number {
  const match = materialStartPattern.exec(src);
  return match ? match.index : -1;
}

export function tokenizeMaterialLine(
  src: string,
): { type: "material"; raw: string; referenceId: string } | undefined {
  const match = materialLinePattern.exec(src);
  if (!match) return undefined;
  return { type: "material", raw: match[0], referenceId: match[1] };
}

export function parseMaterialLine(line: string): string | undefined {
  const match = /^::material\{ref="([^"]+)"\}$/u.exec(line.trim());
  return match?.[1];
}

function collectIds(node: JSONContent, ids: string[]): void {
  if (node.type === "material") {
    const referenceId = node.attrs?.referenceId;
    if (typeof referenceId === "string" && referenceId !== "") {
      ids.push(referenceId);
    }
    return;
  }
  for (const child of node.content ?? []) {
    collectIds(child, ids);
  }
}

export function collectMaterialReferenceIds(document: JSONContent): string[] {
  const ids: string[] = [];
  collectIds(document, ids);
  return ids;
}
