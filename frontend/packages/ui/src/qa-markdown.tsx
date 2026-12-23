import { qaCitationMarkdown } from "@project2/contracts/qa-citations";
import { Fragment, useEffect, useRef, useState, type CSSProperties, type ReactNode } from "react";
import {
  renderBlocks,
  type BlockRenderOptions,
  type MarkdownRenderers,
} from "./qa-markdown-blocks";
import { highlightCode } from "./qa-markdown-code-fallback";
import {
  highlightCodeTokens,
  normalizeShikiLanguage,
  renderKatex,
  renderMermaidSvg,
  safeShikiColor,
  validateMermaidSource,
  type ShikiLine,
  type ShikiToken,
} from "./qa-markdown-extensions";
import { latexToReadable } from "./qa-markdown-math";
import type { QaMarkdownCitation, QaMarkdownProps } from "./qa-markdown-types";

export type { QaMarkdownCitation, QaMarkdownProps } from "./qa-markdown-types";

function KatexMath({ expression, display }: { expression: string; display: boolean }) {
  const [loaded, setLoaded] = useState<{
    expression: string;
    display: boolean;
    html: string;
  } | null>(null);
  const hostRef = useRef<HTMLSpanElement | null>(null);
  const rendered =
    loaded && loaded.expression === expression && loaded.display === display ? loaded.html : null;

  useEffect(() => {
    let active = true;
    void renderKatex(expression, display).then((result) => {
      if (active && result) setLoaded({ expression, display, html: result.html });
    });
    return () => {
      active = false;
    };
  }, [expression, display]);

  useEffect(() => {
    const host = hostRef.current;
    if (!host || rendered === null) return;
    // Only allowlist-validated KaTeX markup is parsed into an inert document.
    const parsed = new DOMParser().parseFromString(rendered, "text/html");
    const nodes = Array.from(parsed.body.childNodes).map((node) => document.importNode(node, true));
    host.replaceChildren(...nodes);
    return () => {
      host.replaceChildren();
    };
  }, [rendered]);

  const Tag = display ? "div" : "span";
  if (rendered === null) {
    const label = latexToReadable(expression);
    return (
      <Tag
        className={display ? "qa-math qa-math-block" : "qa-math qa-math-inline"}
        role="math"
        aria-label={expression}
        data-extension="katex-fallback"
      >
        {label || expression}
      </Tag>
    );
  }
  return (
    <Tag
      className={display ? "qa-math qa-math-block qa-katex" : "qa-math qa-math-inline qa-katex"}
      data-extension="katex"
      data-state="rendered"
      aria-label={expression}
    >
      <span ref={hostRef} className="qa-katex-content" />
    </Tag>
  );
}

function renderMath(expression: string, display: boolean, key: string): ReactNode {
  return <KatexMath key={key} expression={expression} display={display} />;
}

function tokenStyle(token: ShikiToken): CSSProperties | undefined {
  const style: CSSProperties = {};
  const color = safeShikiColor(token.color);
  if (color) style.color = color;
  const fontStyle = token.fontStyle && token.fontStyle > 0 ? token.fontStyle : 0;
  if (fontStyle & 1) style.fontStyle = "italic";
  if (fontStyle & 2) style.fontWeight = 600;
  const decoration = [fontStyle & 4 ? "underline" : "", fontStyle & 8 ? "line-through" : ""]
    .filter(Boolean)
    .join(" ");
  if (decoration !== "") style.textDecoration = decoration;
  return Object.keys(style).length > 0 ? style : undefined;
}

function ShikiLines({ lines }: { lines: readonly ShikiLine[] }) {
  return (
    <>
      {lines.map((line, lineIndex) => (
        <Fragment key={lineIndex}>
          {lineIndex > 0 ? "\n" : null}
          {line.map((token, tokenIndex) => (
            <span key={tokenIndex} className="qa-shiki-token" style={tokenStyle(token)}>
              {token.content}
            </span>
          ))}
        </Fragment>
      ))}
    </>
  );
}

function ShikiCode({ code, language }: { code: string; language: string }) {
  const [loaded, setLoaded] = useState<{
    code: string;
    language: string;
    lines: ShikiLine[];
  } | null>(null);
  const lines =
    loaded && loaded.code === code && loaded.language === language ? loaded.lines : null;

  useEffect(() => {
    let active = true;
    if (!normalizeShikiLanguage(language)) return;
    void highlightCodeTokens(code, language).then((result) => {
      if (active && result) setLoaded({ code, language, lines: result });
    });
    return () => {
      active = false;
    };
  }, [code, language]);

  if (lines === null) {
    return (
      <pre
        className="qa-code-block"
        data-language={language || undefined}
        data-extension="shiki-fallback"
      >
        <code>{highlightCode(code, language)}</code>
      </pre>
    );
  }
  return (
    <pre
      className="qa-code-block qa-shiki"
      data-language={language || undefined}
      data-extension="shiki"
      data-state="rendered"
    >
      <code>
        <ShikiLines lines={lines} />
      </code>
    </pre>
  );
}

function MermaidDiagram({ source }: { source: string }) {
  const [loaded, setLoaded] = useState<{ source: string; dataUrl: string } | null>(null);
  const dataUrl = loaded && loaded.source === source ? loaded.dataUrl : null;

  useEffect(() => {
    let active = true;
    if (!validateMermaidSource(source)) return;
    void renderMermaidSvg(source).then((result) => {
      if (active && result) setLoaded({ source, dataUrl: result.dataUrl });
    });
    return () => {
      active = false;
    };
  }, [source]);

  if (dataUrl === null) {
    return (
      <figure className="qa-mermaid" data-extension="mermaid" data-state="source-fallback">
        <figcaption>Mermaid 图表</figcaption>
        <pre>
          <code>{source}</code>
        </pre>
      </figure>
    );
  }
  return (
    <figure className="qa-mermaid" data-extension="mermaid" data-state="rendered">
      <figcaption>Mermaid 图表</figcaption>
      <img className="qa-mermaid-image" src={dataUrl} alt="Mermaid 图表" />
    </figure>
  );
}

function UnclosedCodeFence({ text }: { text: string }) {
  return (
    <pre className="qa-code-fallback" data-state="unclosed">
      <code>{text}</code>
    </pre>
  );
}

/**
 * Shared safe Markdown renderer for QA originals and authorized admin evidence.
 * Raw HTML stays literal text, unsafe links and images never activate, citation markers only
 * bind frozen server ordinals, and optional extensions fall back to source while offline.
 */
export function QaMarkdown({
  markdown,
  citations = [],
  renderCitation,
  className,
  variant = "answer",
}: QaMarkdownProps) {
  if (markdown === "") return null;
  const byOrdinal = new Map<number, QaMarkdownCitation>();
  for (const citation of citations) {
    if (!byOrdinal.has(citation.ordinal)) byOrdinal.set(citation.ordinal, citation);
  }
  const display =
    variant === "answer" || variant === "evidence"
      ? qaCitationMarkdown(markdown, citations)
      : markdown;
  const lines = display.replace(/\r\n?/gu, "\n").split("\n");
  const renderers: MarkdownRenderers = {
    renderMath: (expression, display, key) => renderMath(expression, display, key),
    renderCode: (code, language) => <ShikiCode code={code} language={language} />,
    renderMermaid: (source) => <MermaidDiagram source={source} />,
    renderUnclosedCode: (text) => <UnclosedCodeFence text={text} />,
  };
  const options: BlockRenderOptions = {
    citations: byOrdinal,
    ...(renderCitation ? { renderCitation } : {}),
    allowCitations: true,
    renderers,
  };
  const blocks = renderBlocks(lines, variant, options);
  return (
    <div className={`qa-markdown qa-markdown-${variant}${className ? ` ${className}` : ""}`}>
      {blocks}
    </div>
  );
}
