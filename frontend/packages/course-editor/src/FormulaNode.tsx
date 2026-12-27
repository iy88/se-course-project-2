import { Node } from "@tiptap/core";
import { NodeViewWrapper, ReactNodeViewRenderer, type ReactNodeViewProps } from "@tiptap/react";
import { KatexMath, parseMathInline } from "@project2/ui/course-markdown";
import { FormulaInput } from "./FormulaInput";

function FormulaView({ node, editor, updateAttributes }: ReactNodeViewProps) {
  const display = node.type.name === "blockFormula";
  const expression = String(node.attrs.expression);
  return (
    <NodeViewWrapper as={display ? "div" : "span"} className="formula-node" contentEditable={false}>
      <FormulaInput
        disabled={!editor.isEditable}
        initial={expression}
        fixedDisplay={display}
        onInsert={(value) => updateAttributes({ expression: value })}
      >
        <KatexMath display={display} expression={expression} />
      </FormulaInput>
    </NodeViewWrapper>
  );
}

function formula(display: boolean) {
  const name = display ? "blockFormula" : "inlineFormula";
  return Node.create({
    name,
    group: display ? "block" : "inline",
    inline: !display,
    atom: true,
    selectable: true,
    addAttributes() {
      return { expression: { default: "" } };
    },
    renderHTML({ node }) {
      return [
        display ? "div" : "span",
        { "data-latex": node.attrs.expression },
        node.attrs.expression,
      ];
    },
    addNodeView() {
      return ReactNodeViewRenderer(FormulaView);
    },
    markdownTokenizer: {
      name,
      level: display ? "block" : "inline",
      start(src) {
        return src.indexOf(display ? "$$" : "$");
      },
      tokenize(src) {
        if (!display) {
          const math = parseMathInline(src, 0);
          if (math) return { type: name, raw: src.slice(0, math.end), expression: math.expression };
          return;
        }
        const match =
          /^ {0,3}\$\$([^\n]+?)\$\$[ \t]*(?:\r?\n|$)/u.exec(src) ??
          /^ {0,3}\$\$[ \t]*\r?\n([\s\S]+?)\r?\n {0,3}\$\$[ \t]*(?:\r?\n|$)/u.exec(src);
        if (match?.[1].trim()) return { type: name, raw: match[0], expression: match[1].trim() };
      },
    },
    parseMarkdown(token) {
      return { type: name, attrs: { expression: token.expression } };
    },
    renderMarkdown(node) {
      return formulaMarkdown(String(node.attrs?.expression), display);
    },
  });
}

export function formulaMarkdown(expression: string, display: boolean) {
  return display ? "$$\n" + expression + "\n$$" : "$" + expression + "$";
}

export const InlineFormula = formula(false);
export const BlockFormula = formula(true);
