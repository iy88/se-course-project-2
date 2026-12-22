import { Fragment, type ReactNode } from "react";

const keywordSets: Record<string, Set<string>> = {
  javascript: new Set(
    "await async break case catch class const continue default delete do else export extends finally for function if import in instanceof let new return super switch this throw try typeof var void while yield true false null undefined".split(
      " ",
    ),
  ),
  typescript: new Set(
    "abstract as async await break case catch class const constructor continue declare default delete do else enum export extends false finally for from function if implements import in instanceof interface keyof let namespace new null private protected public readonly return static super switch this throw true try type typeof undefined var void while yield".split(
      " ",
    ),
  ),
  java: new Set(
    "abstract assert boolean break byte case catch char class const continue default do double else enum extends final finally float for goto if implements import instanceof int interface long native new package private protected public return short static strictfp super switch synchronized this throw throws transient try void volatile while record sealed permits true false null".split(
      " ",
    ),
  ),
  sql: new Set(
    "select from where and or not null is in like order by group having join left right inner outer on as insert update delete values set create table alter drop index primary key foreign references limit offset distinct union all case when then else end true false".split(
      " ",
    ),
  ),
  python: new Set(
    "and as assert async await break class continue def del elif else except False finally for from global if import in is lambda None nonlocal not or pass raise return True try while with yield".split(
      " ",
    ),
  ),
  bash: new Set(
    "if then else elif fi for while do done case esac function in export local readonly declare return exit set unset true false".split(
      " ",
    ),
  ),
};

function languageKey(language: string): string {
  const lower = language.toLowerCase();
  if (lower === "js" || lower === "jsx" || lower === "mjs") return "javascript";
  if (lower === "ts" || lower === "tsx") return "typescript";
  if (lower === "py") return "python";
  if (lower === "sh" || lower === "shell" || lower === "zsh") return "bash";
  return lower;
}

export function highlightCode(code: string, language: string): ReactNode {
  const key = languageKey(language);
  const keywords = keywordSets[key];
  if (!keywords) return code;
  const words = [...keywords].sort((left, right) => right.length - left.length).join("|");
  const pattern = new RegExp(
    `(\\/\\*[\\s\\S]*?\\*\\/|\\/\\/[^\\n]*|#[^\\n]*|"(?:\\\\.|[^"\\\\])*"|'(?:\\\\.|[^'\\\\])*'|\\b(?:${words})\\b|\\b\\d+(?:\\.\\d+)?\\b)`,
    "gu",
  );
  const parts = code.split(pattern);
  return parts.map((part, index) => {
    if (part === "") return null;
    if (/^\/\*|^\/\/|^#/u.test(part))
      return (
        <span key={index} className="qa-code-comment">
          {part}
        </span>
      );
    if (/^["']/u.test(part))
      return (
        <span key={index} className="qa-code-string">
          {part}
        </span>
      );
    if (/^(?:[0-9]|\b\d)/u.test(part) && !keywords.has(part.toLowerCase())) {
      if (/^\d/u.test(part))
        return (
          <span key={index} className="qa-code-number">
            {part}
          </span>
        );
    }
    if (keywords.has(part))
      return (
        <span key={index} className="qa-code-keyword">
          {part}
        </span>
      );
    return <Fragment key={index}>{part}</Fragment>;
  });
}
