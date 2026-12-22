/// <reference lib="esnext.disposable" />
import type { KatexOptions } from "katex";
import type { InitializeConfig } from "mermaid";

export type KatexResult = { html: string };

export type ShikiToken = {
  content: string;
  color?: string;
  fontStyle?: number;
};

export type ShikiLine = readonly ShikiToken[];

export type MermaidResult = {
  svg: string;
  dataUrl: string;
  diagramType: string;
};

function lazyPromise<T>(load: () => Promise<T>): () => Promise<T> {
  let promise: Promise<T> | null = null;
  return () => {
    if (promise) return promise;
    const pending = load();
    promise = pending;
    pending.catch(() => {
      if (promise === pending) promise = null;
    });
    return pending;
  };
}

type KatexModule = {
  renderToString: (tex: string, options?: KatexOptions) => string;
};

const loadKatex = lazyPromise<KatexModule>(async () => {
  if (typeof document !== "undefined") {
    await import("katex/dist/katex.min.css").catch(() => undefined);
  }
  const loaded = await import("katex");
  const katex = ((loaded as { default?: unknown }).default ?? loaded) as KatexModule;
  if (typeof katex.renderToString !== "function") throw new Error("KaTeX unavailable");
  return katex;
});

export async function renderKatex(
  expression: string,
  display: boolean,
): Promise<KatexResult | null> {
  if (!validateKatexExpression(expression)) return null;
  try {
    const katex = await loadKatex();
    const html = katex.renderToString(expression.trim(), katexOptions(display));
    if (typeof html !== "string" || !validateKatexHtml(html)) return null;
    return { html };
  } catch {
    return null;
  }
}

const SHIKI_THEME = "github-light";
const SHIKI_LANGUAGE_LOADERS: Record<string, () => Promise<unknown>> = {
  bash: () => import("shiki/langs/bash.mjs"),
  c: () => import("shiki/langs/c.mjs"),
  cpp: () => import("shiki/langs/cpp.mjs"),
  css: () => import("shiki/langs/css.mjs"),
  go: () => import("shiki/langs/go.mjs"),
  html: () => import("shiki/langs/html.mjs"),
  java: () => import("shiki/langs/java.mjs"),
  javascript: () => import("shiki/langs/javascript.mjs"),
  json: () => import("shiki/langs/json.mjs"),
  jsx: () => import("shiki/langs/jsx.mjs"),
  kotlin: () => import("shiki/langs/kotlin.mjs"),
  markdown: () => import("shiki/langs/markdown.mjs"),
  python: () => import("shiki/langs/python.mjs"),
  rust: () => import("shiki/langs/rust.mjs"),
  sql: () => import("shiki/langs/sql.mjs"),
  swift: () => import("shiki/langs/swift.mjs"),
  typescript: () => import("shiki/langs/typescript.mjs"),
  tsx: () => import("shiki/langs/tsx.mjs"),
  xml: () => import("shiki/langs/xml.mjs"),
  yaml: () => import("shiki/langs/yaml.mjs"),
};

const SHIKI_ALIASES: Record<string, string> = {
  js: "javascript",
  mjs: "javascript",
  cjs: "javascript",
  ts: "typescript",
  py: "python",
  sh: "bash",
  shell: "bash",
  zsh: "bash",
  "c++": "cpp",
  md: "markdown",
  yml: "yaml",
  htm: "html",
  rs: "rust",
};

export function normalizeShikiLanguage(language: string): string | undefined {
  const key = language.trim().toLowerCase();
  if (key === "") return undefined;
  const canonical = SHIKI_ALIASES[key] ?? key;
  return Object.prototype.hasOwnProperty.call(SHIKI_LANGUAGE_LOADERS, canonical)
    ? canonical
    : undefined;
}

export function safeShikiColor(value: unknown): string | undefined {
  if (typeof value !== "string") return undefined;
  const color = value.trim();
  if (color === "") return undefined;
  if (!/^(?:#[0-9a-f]{3,8}|(?:rgb|hsl)a?\([\d.,%\s+/+-]+\)|[a-z]{3,20})$/iu.test(color)) {
    return undefined;
  }
  return color;
}

type ShikiTokenLine = Array<{ content?: unknown; color?: unknown; fontStyle?: unknown }>;
type ShikiHighlighter = {
  codeToTokens: (
    code: string,
    options: { lang: string; theme: string },
  ) => { tokens: ShikiTokenLine[] };
  loadLanguage: (...langs: unknown[]) => Promise<void>;
};
type ShikiCoreModule = {
  createHighlighterCore: (options: {
    themes: unknown[];
    langs: unknown[];
    engine: unknown;
  }) => Promise<ShikiHighlighter>;
};

const shikiLanguageLoads = new Map<string, Promise<void>>();

function shikiModuleExport(module: unknown): unknown {
  if (typeof module === "object" && module !== null && "default" in module) {
    return (module as { default: unknown }).default;
  }
  return module;
}

const getShikiEngine = lazyPromise<unknown>(() =>
  import("shiki/engine/javascript").then((module) => {
    const createEngine = (module as { createJavaScriptRegexEngine?: () => unknown })
      .createJavaScriptRegexEngine;
    if (typeof createEngine !== "function") throw new Error("Shiki engine unavailable");
    return createEngine();
  }),
);

const getShikiTheme = lazyPromise<unknown>(() =>
  import("shiki/themes/github-light.mjs").then(shikiModuleExport),
);

const getShikiHighlighter = lazyPromise<ShikiHighlighter>(async () => {
  const [coreModule, theme, engine] = await Promise.all([
    import("shiki/core") as Promise<ShikiCoreModule>,
    getShikiTheme(),
    getShikiEngine(),
  ]);
  const createHighlighterCore = coreModule.createHighlighterCore;
  if (typeof createHighlighterCore !== "function") throw new Error("Shiki unavailable");
  return createHighlighterCore({ themes: [theme], langs: [], engine });
});

async function getShikiHighlighterForLanguage(language: string): Promise<ShikiHighlighter> {
  const highlighter = await getShikiHighlighter();
  let pending = shikiLanguageLoads.get(language);
  if (!pending) {
    const loader = SHIKI_LANGUAGE_LOADERS[language];
    if (!loader) throw new Error("Unsupported language");
    pending = (async () => {
      const languageModule = await loader();
      await highlighter.loadLanguage(shikiModuleExport(languageModule));
    })();
    shikiLanguageLoads.set(language, pending);
    pending.catch(() => {
      if (shikiLanguageLoads.get(language) === pending) shikiLanguageLoads.delete(language);
    });
  }
  await pending;
  return highlighter;
}

export async function highlightCodeTokens(
  code: string,
  language: string,
): Promise<ShikiLine[] | null> {
  const normalized = normalizeShikiLanguage(language);
  if (!normalized) return null;
  try {
    const highlighter = await getShikiHighlighterForLanguage(normalized);
    const result = highlighter.codeToTokens(code, { lang: normalized, theme: SHIKI_THEME });
    if (!result || !Array.isArray(result.tokens)) return null;
    const lines: ShikiLine[] = [];
    for (const line of result.tokens) {
      const tokens: ShikiToken[] = [];
      for (const token of line) {
        const content = typeof token.content === "string" ? token.content : "";
        const color = safeShikiColor(token.color);
        const fontStyle =
          typeof token.fontStyle === "number" && Number.isFinite(token.fontStyle)
            ? token.fontStyle
            : undefined;
        tokens.push({
          content,
          ...(color ? { color } : {}),
          ...(fontStyle !== undefined ? { fontStyle } : {}),
        });
      }
      lines.push(tokens);
    }
    return lines;
  } catch {
    return null;
  }
}

type MermaidModule = {
  initialize: (config: InitializeConfig) => void;
  render: (
    id: string,
    text: string,
    options?: { config?: InitializeConfig },
  ) => Promise<{ svg?: unknown; diagramType?: unknown }>;
};

let mermaidSequence = 0;

const loadMermaid = lazyPromise<MermaidModule>(() =>
  import("mermaid").then((loaded) => {
    const mermaid = ((loaded as { default?: unknown }).default ?? loaded) as MermaidModule;
    if (typeof mermaid.initialize !== "function" || typeof mermaid.render !== "function") {
      throw new Error("Mermaid unavailable");
    }
    mermaid.initialize(mermaidSecurityConfig());
    return mermaid;
  }),
);

export async function renderMermaidSvg(source: string): Promise<MermaidResult | null> {
  if (!validateMermaidSource(source)) return null;
  try {
    const mermaid = await loadMermaid();
    mermaidSequence += 1;
    const result = await mermaid.render(`qa-mermaid-${mermaidSequence}`, source, {
      config: mermaidSecurityConfig(),
    });
    const svg = typeof result?.svg === "string" ? result.svg : "";
    if (svg === "" || !validateMermaidSvg(svg)) return null;
    const diagramType = typeof result?.diagramType === "string" ? result.diagramType : "";
    const dataUrl = `data:image/svg+xml;charset=utf-8,${encodeURIComponent(svg)}`;
    return { svg, dataUrl, diagramType };
  } catch {
    return null;
  }
}

type MarkupAttribute = {
  name: string;
  lower: string;
  value: string;
};

type ParsedTag = {
  name: string;
  lower: string;
  closing: boolean;
  selfClosing: boolean;
  attributes: MarkupAttribute[];
  end: number;
};

function createTag(
  name: string,
  lower: string,
  closing: boolean,
  selfClosing: boolean,
  attributes: MarkupAttribute[],
  end: number,
): ParsedTag {
  return { name, lower, closing, selfClosing, attributes, end };
}

const NAMED_ENTITIES: Record<string, string> = {
  quot: '"',
  amp: "&",
  lt: "<",
  gt: ">",
  apos: "'",
  colon: ":",
  tab: "\t",
  newline: "\n",
  nbsp: "\u00a0",
};

function decodeEntities(value: string): string {
  return value.replace(
    /&(?:#x([0-9a-f]+)|#(\d+)|([a-z][a-z0-9]+));/giu,
    (
      match: string,
      hex: string | undefined,
      decimal: string | undefined,
      name: string | undefined,
    ) => {
      if (hex) {
        const code = Number.parseInt(hex, 16);
        return Number.isFinite(code) && code >= 0 && code <= 0x10ffff
          ? String.fromCodePoint(code)
          : match;
      }
      if (decimal) {
        const code = Number.parseInt(decimal, 10);
        return Number.isFinite(code) && code >= 0 && code <= 0x10ffff
          ? String.fromCodePoint(code)
          : match;
      }
      const mapped = name ? NAMED_ENTITIES[name.toLowerCase()] : undefined;
      return mapped ?? match;
    },
  );
}

function skipWhitespace(markup: string, start: number): number {
  let index = start;
  while (index < markup.length && /\s/u.test(markup[index] ?? "")) index += 1;
  return index;
}

function parseClosingTag(
  markup: string,
  name: string,
  lower: string,
  start: number,
): ParsedTag | null {
  const index = skipWhitespace(markup, start);
  if (markup[index] !== ">") return null;
  return createTag(name, lower, true, false, [], index + 1);
}

function parseAttribute(
  markup: string,
  start: number,
): { attribute: MarkupAttribute; next: number } | null {
  if (!/[A-Za-z_:]/u.test(markup[start] ?? "")) return null;
  let index = start;
  while (index < markup.length && /[A-Za-z0-9_.:-]/u.test(markup[index] ?? "")) index += 1;
  const name = markup.slice(start, index);
  index = skipWhitespace(markup, index);
  if (markup[index] !== "=") return null;
  index = skipWhitespace(markup, index + 1);
  const quote = markup[index];
  if (quote !== '"' && quote !== "'") return null;
  index += 1;
  const valueStart = index;
  while (index < markup.length && markup[index] !== quote) {
    if (markup[index] === "<") return null;
    index += 1;
  }
  if (index >= markup.length) return null;
  const value = markup.slice(valueStart, index);
  return {
    attribute: { name, lower: name.toLowerCase(), value },
    next: index + 1,
  };
}

function parseOpenTag(
  markup: string,
  name: string,
  lower: string,
  start: number,
): ParsedTag | null {
  const attributes: MarkupAttribute[] = [];
  let index = start;
  while (index < markup.length) {
    index = skipWhitespace(markup, index);
    if (index >= markup.length) return null;
    const char = markup[index];
    if (char === ">") return createTag(name, lower, false, false, attributes, index + 1);
    if (char === "/" && markup[index + 1] === ">") {
      return createTag(name, lower, false, true, attributes, index + 2);
    }
    const parsed = parseAttribute(markup, index);
    if (!parsed) return null;
    attributes.push(parsed.attribute);
    index = parsed.next;
  }
  return null;
}

function parseTag(markup: string, start: number): ParsedTag | null {
  if (markup[start] !== "<") return null;
  let index = start + 1;
  if (index >= markup.length || markup[index] === "!" || markup[index] === "?") return null;
  let closing = false;
  if (markup[index] === "/") {
    closing = true;
    index += 1;
  }
  if (!/[A-Za-z]/u.test(markup[index] ?? "")) return null;
  const nameStart = index;
  while (index < markup.length && /[A-Za-z0-9:_-]/u.test(markup[index] ?? "")) index += 1;
  const name = markup.slice(nameStart, index);
  const lower = name.toLowerCase();
  if (closing) return parseClosingTag(markup, name, lower, index);
  return parseOpenTag(markup, name, lower, index);
}

function isSafeCssValue(raw: string): boolean {
  const value = decodeEntities(raw);
  if (value.length > 20000 || hasControlCharacters(value)) return false;
  if (
    /(?:expression\s*\(|javascript\s*:|vbscript\s*:|data\s*:|blob\s*:|@import|@charset|@namespace|@font-face|behavior\s*:|-moz-binding)/iu.test(
      value,
    )
  ) {
    return false;
  }
  const urls = [...value.matchAll(/url\s*\(([^)]*)\)/giu)];
  const urlMarkers = value.match(/url\s*\(/giu)?.length ?? 0;
  if (urls.length !== urlMarkers) return false;
  for (const match of urls) {
    const argument = (match[1] ?? "")
      .trim()
      .replace(/^['"]|['"]$/gu, "")
      .trim();
    if (!/^#[A-Za-z0-9_.:-]+$/u.test(argument)) return false;
  }
  return !/<\/?[A-Za-z]/u.test(value);
}

function isSafeStyleAttribute(raw: string): boolean {
  if (!isSafeCssValue(raw)) return false;
  const value = decodeEntities(raw);
  for (const declaration of value.split(";")) {
    const trimmed = declaration.trim();
    if (trimmed === "") continue;
    const colon = trimmed.indexOf(":");
    if (colon <= 0) return false;
    const property = trimmed.slice(0, colon).trim();
    const propertyValue = trimmed.slice(colon + 1).trim();
    if (!/^(?:--[A-Za-z0-9_-]+|-?[A-Za-z][A-Za-z0-9-]*)$/u.test(property)) return false;
    if (propertyValue === "" || !isSafeCssValue(propertyValue)) return false;
  }
  return true;
}

function isSafeCssText(raw: string): boolean {
  const value = decodeEntities(raw);
  if (value.includes("@") || /<>/u.test(value)) return false;
  return isSafeCssValue(raw);
}

function hasControlCharacters(value: string): boolean {
  for (let index = 0; index < value.length; index += 1) {
    const code = value.charCodeAt(index);
    if (code <= 8 || code === 11 || code === 12 || (code >= 14 && code <= 31)) return true;
  }
  return false;
}

function bracesBalanced(value: string): boolean {
  let depth = 0;
  for (let index = 0; index < value.length; index += 1) {
    const char = value[index];
    if (char === "\\") {
      index += 1;
      continue;
    }
    if (char === "{") depth += 1;
    else if (char === "}") {
      depth -= 1;
      if (depth < 0) return false;
    }
  }
  return depth === 0;
}

const KATEX_MAX_EXPRESSION_LENGTH = 4096;
const KATEX_TRUST_COMMAND =
  /\\(?:href|url|includegraphics|htmlClass|htmlId|htmlStyle|htmlData)(?![A-Za-z])/u;

export function katexOptions(display: boolean): KatexOptions {
  return {
    displayMode: display,
    throwOnError: true,
    trust: false,
    strict: "ignore",
    output: "htmlAndMathml",
    globalGroup: false,
    maxSize: 12,
    maxExpand: 1000,
    errorColor: "#cc0000",
    leqno: false,
    fleqn: false,
  };
}

export function validateKatexExpression(expression: string): boolean {
  if (typeof expression !== "string") return false;
  const trimmed = expression.trim();
  if (trimmed === "" || trimmed.length > KATEX_MAX_EXPRESSION_LENGTH) return false;
  if (hasControlCharacters(trimmed) || !bracesBalanced(trimmed)) return false;
  if (KATEX_TRUST_COMMAND.test(trimmed)) return false;
  return !/(?:javascript|vbscript|data)\s*:/iu.test(trimmed);
}

const KATEX_TAGS = new Set([
  "math",
  "semantics",
  "annotation",
  "mrow",
  "mi",
  "mn",
  "mo",
  "mtext",
  "mspace",
  "mfrac",
  "msqrt",
  "mroot",
  "mstyle",
  "mpadded",
  "mphantom",
  "menclose",
  "merror",
  "msub",
  "msup",
  "msubsup",
  "munder",
  "mover",
  "munderover",
  "mmultiscripts",
  "mprescripts",
  "none",
  "mtable",
  "mtr",
  "mtd",
  "mlabeledtr",
  "mglyph",
  "maligngroup",
  "malignmark",
  "mstack",
  "mlongdiv",
  "msgroup",
  "msrow",
  "mscarries",
  "mscarry",
  "msline",
  "span",
  "svg",
  "path",
  "g",
  "line",
  "rect",
]);

const KATEX_ATTRIBUTES = new Set([
  "class",
  "style",
  "aria-hidden",
  "xmlns",
  "encoding",
  "mathvariant",
  "mathcolor",
  "mathbackground",
  "mathsize",
  "displaystyle",
  "scriptlevel",
  "columnalign",
  "columnspacing",
  "columnlines",
  "columnwidth",
  "rowalign",
  "rowspacing",
  "rowlines",
  "rowspan",
  "columnspan",
  "equalcolumns",
  "equalrows",
  "frame",
  "framespacing",
  "linethickness",
  "denomalign",
  "numalign",
  "width",
  "height",
  "depth",
  "lspace",
  "rspace",
  "stretchy",
  "symmetric",
  "maxsize",
  "minsize",
  "movablelimits",
  "fence",
  "separator",
  "form",
  "largeop",
  "accent",
  "accentunder",
  "notation",
  "voffset",
  "dir",
  "display",
  "viewbox",
  "preserveaspectratio",
  "d",
  "fill",
  "stroke",
  "stroke-width",
  "stroke-linecap",
  "stroke-linejoin",
  "x1",
  "y1",
  "x2",
  "y2",
  "x",
  "y",
]);

const KATEX_VALUE_PATTERNS: Record<string, RegExp> = {
  d: /^[A-Za-z0-9.,\s+\-eE]+$/u,
  viewbox: /^[\d.\s+\-eE,]+$/u,
  width: /^[+-]?[\d.]+\s*(?:em|ex|px|pt|pc|in|cm|mm|mu|%)?$/u,
  height: /^[+-]?[\d.]+\s*(?:em|ex|px|pt|pc|in|cm|mm|mu|%)?$/u,
  preserveaspectratio: /^[A-Za-z\s]+$/u,
  encoding: /^[A-Za-z0-9/+._-]+$/u,
  "aria-hidden": /^(?:true|false)$/u,
  class: /^[A-Za-z0-9_\s-]+$/u,
};

function validateKatexAttribute(name: string, rawValue: string): boolean {
  if (name.startsWith("on") || !KATEX_ATTRIBUTES.has(name)) return false;
  if (name === "style") return isSafeStyleAttribute(rawValue);
  const value = decodeEntities(rawValue);
  if (value.length > 10000 || hasControlCharacters(value)) return false;
  const pattern = KATEX_VALUE_PATTERNS[name];
  if (pattern) return pattern.test(value);
  return isSafeCssValue(rawValue);
}

export const MERMAID_MAX_SOURCE_LENGTH = 12000;
export const MERMAID_MAX_OUTPUT_LENGTH = 300000;

export function mermaidSecurityConfig(): InitializeConfig {
  return {
    startOnLoad: false,
    securityLevel: "stricter",
    suppressErrorRendering: true,
    imageLabels: false,
    linkSchemes: [],
    theme: "default",
    logLevel: "fatal",
    limits: {
      maxSourceLength: MERMAID_MAX_SOURCE_LENGTH,
      maxOutputLength: MERMAID_MAX_OUTPUT_LENGTH,
      maxEdges: 200,
      maxNodes: 500,
      maxDepth: 8,
      maxLayoutWork: 250000,
    },
  };
}

export function validateMermaidSource(source: string): boolean {
  if (typeof source !== "string") return false;
  if (source.length === 0 || source.length > MERMAID_MAX_SOURCE_LENGTH) return false;
  if (hasControlCharacters(source)) return false;
  const trimmed = source.trim();
  if (trimmed === "") return false;
  if (/^---(?:\r?\n|$)/u.test(trimmed)) return false;
  if (/%%\s*\{/u.test(source)) return false;
  if (/(?:^|[;\r\n])\s*click(?:\s|$)/imu.test(source)) return false;
  if (/(?:javascript|vbscript|data)\s*:/iu.test(source)) return false;
  if (
    /<\s*\/?\s*(?:script|iframe|object|embed|foreignobject|img|svg|a|link|style)\b/iu.test(source)
  ) {
    return false;
  }
  return true;
}

const MERMAID_SVG_TAGS = new Set([
  "svg",
  "g",
  "defs",
  "marker",
  "path",
  "rect",
  "circle",
  "ellipse",
  "line",
  "polyline",
  "polygon",
  "text",
  "tspan",
  "textpath",
  "title",
  "desc",
  "clippath",
  "lineargradient",
  "radialgradient",
  "stop",
  "mask",
  "pattern",
  "style",
  "symbol",
  "filter",
  "feblend",
  "fecolormatrix",
  "fecomponenttransfer",
  "fecomposite",
  "feconvolvematrix",
  "fediffuselighting",
  "fedisplacementmap",
  "fedistantlight",
  "fedropshadow",
  "feflood",
  "fefunca",
  "fefuncb",
  "fefuncg",
  "fefuncr",
  "fegaussianblur",
  "femerge",
  "femergenode",
  "femorphology",
  "feoffset",
  "fepointlight",
  "fespecularlighting",
  "fespotlight",
  "fetile",
  "feturbulence",
]);

const BLOCKED_SVG_ATTRIBUTES = new Set([
  "href",
  "xlink:href",
  "src",
  "srcset",
  "action",
  "formaction",
  "srcdoc",
]);

function validateSvgAttribute(name: string, rawValue: string): boolean {
  if (name.startsWith("on") || BLOCKED_SVG_ATTRIBUTES.has(name)) return false;
  if (name === "style") return isSafeStyleAttribute(rawValue);
  const value = decodeEntities(rawValue);
  if (value.length > 20000 || hasControlCharacters(value)) return false;
  return isSafeCssValue(rawValue);
}

type MarkupDocumentState = {
  stack: string[];
  rootCount: number;
};

type MarkupDocumentPolicy = {
  maxLength: number;
  allowedTags: ReadonlySet<string>;
  validateAttribute: (name: string, rawValue: string) => boolean;
  validateRoot: (tag: ParsedTag) => boolean;
  validateText: (text: string, state: MarkupDocumentState) => boolean;
};

function validateMarkupTag(
  tag: ParsedTag,
  policy: MarkupDocumentPolicy,
  state: MarkupDocumentState,
): boolean {
  if (tag.closing) {
    if (!policy.allowedTags.has(tag.lower) || tag.attributes.length > 0) return false;
    return state.stack.pop() === tag.lower;
  }
  if (!policy.allowedTags.has(tag.lower)) return false;
  if (
    !tag.attributes.every((attribute) => policy.validateAttribute(attribute.lower, attribute.value))
  ) {
    return false;
  }
  if (state.stack.length === 0) {
    if (state.rootCount !== 0 || !policy.validateRoot(tag)) return false;
    state.rootCount = 1;
  }
  if (!tag.selfClosing) state.stack.push(tag.lower);
  return true;
}

function validateMarkupDocument(input: string, policy: MarkupDocumentPolicy): boolean {
  if (typeof input !== "string" || input.length === 0 || input.length > policy.maxLength) {
    return false;
  }
  const state: MarkupDocumentState = { stack: [], rootCount: 0 };
  let index = 0;
  while (index < input.length) {
    const next = input.indexOf("<", index);
    const textEnd = next < 0 ? input.length : next;
    if (!policy.validateText(input.slice(index, textEnd), state)) return false;
    if (next < 0) break;
    const tag = parseTag(input, next);
    if (!tag) return false;
    if (!validateMarkupTag(tag, policy, state)) return false;
    index = tag.end;
  }
  return state.rootCount === 1 && state.stack.length === 0;
}

function isAllowedSvgText(text: string, state: MarkupDocumentState): boolean {
  if (text === "") return true;
  if (hasControlCharacters(text)) return false;
  if (state.stack[state.stack.length - 1] === "style") return isSafeCssText(text);
  if (state.rootCount === 0 && text.trim() !== "") return false;
  return true;
}

const KATEX_MARKUP_POLICY: MarkupDocumentPolicy = {
  maxLength: 200000,
  allowedTags: KATEX_TAGS,
  validateAttribute: validateKatexAttribute,
  validateRoot: () => true,
  validateText: (text) => !hasControlCharacters(text),
};

const MERMAID_MARKUP_POLICY: MarkupDocumentPolicy = {
  maxLength: MERMAID_MAX_OUTPUT_LENGTH,
  allowedTags: MERMAID_SVG_TAGS,
  validateAttribute: validateSvgAttribute,
  validateRoot: (tag) => tag.lower === "svg",
  validateText: (text, state) => isAllowedSvgText(text, state),
};

export function validateKatexHtml(html: string): boolean {
  return validateMarkupDocument(html, KATEX_MARKUP_POLICY);
}

export function validateMermaidSvg(svg: string): boolean {
  if (typeof svg !== "string" || !svg.trimStart().startsWith("<svg")) return false;
  return validateMarkupDocument(svg, MERMAID_MARKUP_POLICY);
}
