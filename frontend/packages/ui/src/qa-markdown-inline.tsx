import { Fragment, type ReactNode } from "react";
import { parseMathInline } from "./qa-markdown-math";
import { citationLine } from "./qa-markdown-patterns";

export type InlineMathRenderer = (expression: string, key: string) => ReactNode;

type InlineState = {
  text: string;
  keyPrefix: string;
  nodes: ReactNode[];
  plain: string;
  index: number;
  renderMath: InlineMathRenderer;
};

type WrapperFactory = (key: string, children: ReactNode[]) => ReactNode;

function safeHref(raw: string): string | undefined {
  const value = raw.trim();
  if (!/^https?:\/\//iu.test(value)) return undefined;
  try {
    const parsed = new URL(value);
    return parsed.protocol === "http:" || parsed.protocol === "https:" ? parsed.href : undefined;
  } catch {
    return undefined;
  }
}

function findClosing(text: string, delimiter: string, from: number): number {
  let index = from;
  while (index < text.length) {
    const found = text.indexOf(delimiter, index);
    if (found < 0) return -1;
    let slashes = 0;
    for (let cursor = found - 1; cursor >= 0 && text[cursor] === "\\"; cursor -= 1) slashes += 1;
    if (slashes % 2 === 0) return found;
    index = found + delimiter.length;
  }
  return -1;
}

function flushPlain(state: InlineState): void {
  if (state.plain === "") return;
  state.nodes.push(
    <Fragment key={`${state.keyPrefix}-t${state.nodes.length}`}>{state.plain}</Fragment>,
  );
  state.plain = "";
}

function consumeTextEscape(state: InlineState): boolean {
  const char = state.text[state.index];
  if (char === "\n") {
    state.plain += "\n";
    state.index += 1;
    return true;
  }
  const next = state.text[state.index + 1] ?? "";
  if (char === "\\" && /[\\`*_{}[\]()#+\-.!|>]/u.test(next)) {
    state.plain += next;
    state.index += 2;
    return true;
  }
  return false;
}

function consumeCodeSpan(state: InlineState): boolean {
  if (state.text[state.index] !== "`") return false;
  const rest = state.text.slice(state.index);
  const ticks = /^`+/u.exec(rest)?.[0] ?? "`";
  const end = findClosing(state.text, ticks, state.index + ticks.length);
  if (end <= state.index + ticks.length) return false;
  flushPlain(state);
  state.nodes.push(
    <code key={`${state.keyPrefix}-c${state.nodes.length}`}>
      {state.text.slice(state.index + ticks.length, end)}
    </code>,
  );
  state.index = end + ticks.length;
  return true;
}

function consumeImage(state: InlineState): boolean {
  const rest = state.text.slice(state.index);
  if (!rest.startsWith("![")) return false;
  const image = /^!\[([^\]]*)\]\(([^)\s]+)(?:\s+"[^"]*")?\)/u.exec(rest);
  if (!image) return false;
  flushPlain(state);
  state.nodes.push(
    <span key={`${state.keyPrefix}-img${state.nodes.length}`} className="qa-markdown-image-text">
      {image[1] || "图片"}
    </span>,
  );
  state.index += image[0].length;
  return true;
}

function consumeLink(state: InlineState): boolean {
  const rest = state.text.slice(state.index);
  if (!rest.startsWith("[") || citationLine.test(rest)) return false;
  const link = /^\[([^\]]+)\]\(([^)\s]+)(?:\s+"([^"]*)")?\)/u.exec(rest);
  if (!link) return false;
  flushPlain(state);
  const href = safeHref(link[2] ?? "");
  const label = renderInline(
    link[1] ?? "",
    `${state.keyPrefix}-l${state.nodes.length}`,
    state.renderMath,
  );
  const key = `${state.keyPrefix}-a${state.nodes.length}`;
  state.nodes.push(
    href ? (
      <a key={key} href={href} target="_blank" rel="noopener noreferrer nofollow">
        {label}
      </a>
    ) : (
      <span key={key} className="qa-unsafe-link">
        {label}
      </span>
    ),
  );
  state.index += link[0].length;
  return true;
}

function consumeAutoLink(state: InlineState): boolean {
  const rest = state.text.slice(state.index);
  if (!rest.startsWith("<") || !/^<https?:\/\//iu.test(rest)) return false;
  const auto = /^<(https?:\/\/[^\s>]+)>/iu.exec(rest);
  if (!auto) return false;
  const href = safeHref(auto[1] ?? "");
  if (!href) return false;
  flushPlain(state);
  state.nodes.push(
    <a
      key={`${state.keyPrefix}-u${state.nodes.length}`}
      href={href}
      target="_blank"
      rel="noopener noreferrer nofollow"
    >
      {auto[1]}
    </a>,
  );
  state.index += auto[0].length;
  return true;
}

function consumeInlineMath(state: InlineState): boolean {
  if (state.text[state.index] !== "$") return false;
  const math = parseMathInline(state.text, state.index);
  if (!math) return false;
  flushPlain(state);
  state.nodes.push(state.renderMath(math.expression, `${state.keyPrefix}-m${state.nodes.length}`));
  state.index = math.end;
  return true;
}

function consumeDelimited(
  state: InlineState,
  marker: string,
  keyCode: string,
  wrap: WrapperFactory,
): boolean {
  const end = findClosing(state.text, marker, state.index + marker.length);
  if (end <= state.index + marker.length) return false;
  flushPlain(state);
  const key = `${state.keyPrefix}-${keyCode}${state.nodes.length}`;
  const children = renderInline(
    state.text.slice(state.index + marker.length, end),
    key,
    state.renderMath,
  );
  state.nodes.push(wrap(key, children));
  state.index = end + marker.length;
  return true;
}

function emphasisMarker(rest: string): string | null {
  if (rest.startsWith("*") && !rest.startsWith("**")) return "*";
  if (rest.startsWith("_") && !rest.startsWith("__")) return "_";
  return null;
}

function consumeEmphasis(state: InlineState): boolean {
  const rest = state.text.slice(state.index);
  if (rest.startsWith("**")) {
    return consumeDelimited(state, "**", "b", (key, children) => (
      <strong key={key}>{children}</strong>
    ));
  }
  if (rest.startsWith("__")) {
    return consumeDelimited(state, "__", "b", (key, children) => (
      <strong key={key}>{children}</strong>
    ));
  }
  if (rest.startsWith("~~")) {
    return consumeDelimited(state, "~~", "d", (key, children) => <del key={key}>{children}</del>);
  }
  const marker = emphasisMarker(rest);
  if (!marker) return false;
  return consumeDelimited(state, marker, "i", (key, children) => <em key={key}>{children}</em>);
}

export function renderInline(
  text: string,
  keyPrefix: string,
  renderMath: InlineMathRenderer,
): ReactNode[] {
  const state: InlineState = { text, keyPrefix, nodes: [], plain: "", index: 0, renderMath };
  while (state.index < text.length) {
    if (consumeTextEscape(state)) continue;
    if (consumeCodeSpan(state)) continue;
    if (consumeImage(state)) continue;
    if (consumeLink(state)) continue;
    if (consumeAutoLink(state)) continue;
    if (consumeInlineMath(state)) continue;
    if (consumeEmphasis(state)) continue;
    state.plain += text[state.index];
    state.index += 1;
  }
  flushPlain(state);
  return state.nodes;
}
