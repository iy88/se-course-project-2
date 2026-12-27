import type { JSONContent, MarkdownToken } from "@tiptap/core";
import { getSchema, resolveExtensions } from "@tiptap/core";
import { MarkdownManager } from "@tiptap/markdown";
import type { SectionMaterialReference } from "./api";
import { courseEditorExtensions } from "./courseEditorExtensions";
import { isAllowedLinkTarget } from "./linkTarget";
import { parseMaterialLine } from "./materialMarkdown";

export type WysiwygSafety =
  | { safe: true }
  | { safe: false; reason: string; rejectsRawHtml: boolean };

const rawHtmlReason =
  "正文含有原始 HTML，无法保存。已保留原文，请改用 Markdown，图片、PDF 或附件请用‘插入资料’。";

const markdownManager = new MarkdownManager({
  extensions: resolveExtensions(courseEditorExtensions),
});

const editorSchema = getSchema(courseEditorExtensions);

const allowedTokenTypes = new Set([
  "space",
  "heading",
  "paragraph",
  "text",
  "strong",
  "em",
  "link",
  "codespan",
  "br",
  "del",
  "hr",
  "blockquote",
  "list",
  "list_item",
  "code",
  "escape",
  "material",
  "inlineFormula",
  "blockFormula",
]);

const unsupportedLabels: Record<string, string> = {
  html: "原始 HTML",
  image: "图片",
  table: "表格",
  def: "引用式链接定义",
  checkbox: "任务列表",
};

function fail(reason: string, rejectsRawHtml = false): WysiwygSafety {
  return { safe: false, reason, rejectsRawHtml };
}

function tokenProblem(token: MarkdownToken): string | undefined {
  if (token.type === "list_item" && token.task) return "任务列表";
  if (token.type === "list" && token.items?.some((item) => item.task)) return "任务列表";
  if (token.type && !allowedTokenTypes.has(token.type)) {
    return unsupportedLabels[token.type] ?? "扩展语法";
  }
  for (const child of token.tokens ?? []) {
    const problem = tokenProblem(child);
    if (problem) return problem;
  }
  for (const item of token.items ?? []) {
    const problem = tokenProblem(item);
    if (problem) return problem;
  }
  return undefined;
}

function hasOnlyUniqueIds(ids: readonly string[]): boolean {
  return new Set(ids).size === ids.length;
}

function sameIdSet(left: readonly string[], right: readonly string[]): boolean {
  if (!hasOnlyUniqueIds(left) || !hasOnlyUniqueIds(right)) return false;
  if (left.length !== right.length) return false;
  const rightIds = new Set(right);
  return left.every((id) => rightIds.has(id));
}

function stripInlineCode(line: string): string {
  return line.replace(/`+[^`]*`+/gu, "");
}

function scanSourceStructure(markdown: string): { markerIds: string[] } | { reason: string } {
  const lines = markdown.replace(/\r\n?/gu, "\n").split("\n");
  const markerIds: string[] = [];
  let fence: { char: string; length: number } | null = null;
  for (const line of lines) {
    const fenceMatch = /^ {0,3}(`{3,}|~{3,})/u.exec(line);
    if (fence) {
      const closing = fenceMatch && fenceMatch[1][0] === fence.char;
      const onlyMarker = closing && /^[ \t]*$/u.test(line.slice(fenceMatch[0].length));
      if (onlyMarker && fenceMatch[1].length >= fence.length) fence = null;
      continue;
    }
    if (fenceMatch) {
      if (fenceMatch[1][0] === "~") {
        return {
          reason: "当前正文使用了暂不支持所见即所得编辑的代码围栏格式，已保留原文并使用源码编辑。",
        };
      }
      fence = { char: fenceMatch[1][0], length: fenceMatch[1].length };
      continue;
    }
    if (!stripInlineCode(line).includes("::material")) continue;
    const referenceId = parseMaterialLine(line);
    if (referenceId === undefined) {
      return {
        reason: "当前正文中的资料标记无法独占一行解析，已保留原文并使用源码编辑。",
      };
    }
    markerIds.push(referenceId);
    if (!hasOnlyUniqueIds(markerIds)) {
      return {
        reason: "当前正文中的资料标记重复，已保留原文并使用源码编辑。",
      };
    }
  }
  return { markerIds };
}

type DocumentInspection = {
  markerIds: string[];
  linkTargets: string[];
  hasNestedMaterial: boolean;
};

function inspectDocument(document: JSONContent): DocumentInspection {
  const markerIds: string[] = [];
  const linkTargets: string[] = [];
  let hasNestedMaterial = false;

  function visit(node: JSONContent, depth: number): void {
    if (node.type === "material") {
      if (depth !== 1) hasNestedMaterial = true;
      const referenceId = node.attrs?.referenceId;
      if (typeof referenceId === "string" && referenceId !== "") markerIds.push(referenceId);
    }
    if (node.type === "text") {
      for (const mark of node.marks ?? []) {
        if (mark.type === "link") {
          const href = mark.attrs?.href;
          linkTargets.push(typeof href === "string" ? href : "");
        }
      }
    }
    for (const child of node.content ?? []) visit(child, depth + 1);
  }

  visit(document, 0);
  return { markerIds, linkTargets, hasNestedMaterial };
}

function validateDocument(
  document: JSONContent,
  sourceMarkers: readonly string[],
  references: readonly SectionMaterialReference[],
): WysiwygSafety {
  const inspected = inspectDocument(document);
  if (inspected.hasNestedMaterial) {
    return fail("当前正文中的资料标记必须位于独立段落，已保留原文并使用源码编辑。");
  }
  if (!sameIdSet(sourceMarkers, inspected.markerIds)) {
    return fail("当前正文中的资料标记无法完整解析为可控资料块，已保留原文并使用源码编辑。");
  }
  const referenceIds = references.map((reference) => reference.referenceId);
  if (!sameIdSet(inspected.markerIds, referenceIds)) {
    return fail("当前正文的资料标记与资料引用列表不一致，已保留原文并使用源码编辑。");
  }
  if (inspected.linkTargets.some((href) => !isAllowedLinkTarget(href))) {
    return fail(
      "当前正文包含不受支持的链接地址（仅支持 http、https、mailto 或站内路径），已保留原文并使用源码编辑。",
    );
  }
  return { safe: true };
}

export function checkWysiwygMarkdown(
  markdown: string,
  references: readonly SectionMaterialReference[],
): WysiwygSafety {
  try {
    const tokens = markdownManager.instance.lexer(markdown);
    let rawHtml = false;
    markdownManager.instance.walkTokens(tokens, (token) => {
      if (token.type === "html") rawHtml = true;
    });
    if (rawHtml) return fail(rawHtmlReason, true);
    const structure = scanSourceStructure(markdown);
    if ("reason" in structure) return fail(structure.reason);
    const referenceIds = references.map((reference) => reference.referenceId);
    if (!hasOnlyUniqueIds(referenceIds)) {
      return fail("资料引用列表中存在重复引用标识，已保留原文并使用源码编辑。");
    }
    if (markdown.trim() === "") {
      if (structure.markerIds.length === 0 && referenceIds.length === 0) return { safe: true };
      return fail("当前正文的资料标记与资料引用列表不一致，已保留原文并使用源码编辑。");
    }
    for (const token of tokens as MarkdownToken[]) {
      const problem = tokenProblem(token);
      if (problem) {
        return fail(
          `当前正文包含暂不支持所见即所得编辑的语法（${problem}），已保留原文并使用源码编辑。`,
        );
      }
    }
    const first = markdownManager.parse(markdown);
    const documentCheck = validateDocument(first, structure.markerIds, references);
    if (!documentCheck.safe) return documentCheck;
    editorSchema.nodeFromJSON(first);
    const serialized = markdownManager.serialize(first);
    const second = markdownManager.parse(serialized);
    if (JSON.stringify(first) !== JSON.stringify(second)) {
      return fail("当前正文的 Markdown 往返转换结果不稳定，已保留原文并使用源码编辑。");
    }
    if (markdownManager.serialize(second) !== serialized) {
      return fail("当前正文的 Markdown 往返转换结果不稳定，已保留原文并使用源码编辑。");
    }
    return { safe: true };
  } catch {
    return fail("当前正文无法安全转换，已保留原文并使用源码编辑。");
  }
}
