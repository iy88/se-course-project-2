import assert from "node:assert/strict";
import { readFile } from "node:fs/promises";
import { test } from "node:test";
import { fileURLToPath } from "node:url";

import {
  highlightCodeTokens,
  katexOptions,
  mermaidSecurityConfig,
  normalizeShikiLanguage,
  renderKatex,
  renderMermaidSvg,
  safeShikiColor,
  validateKatexExpression,
  validateKatexHtml,
  validateMermaidSource,
  validateMermaidSvg,
} from "../src/qa-markdown-extensions.ts";

const sourceDir = fileURLToPath(new URL("../src/", import.meta.url));

test("extensions are loaded only through dynamic imports on demand", async () => {
  const loader = await readFile(`${sourceDir}qa-markdown-extensions.ts`, "utf8");
  const component = await readFile(`${sourceDir}qa-markdown.tsx`, "utf8");
  for (const source of [loader, component]) {
    assert.doesNotMatch(
      source,
      /^\s*import\s+(?!type\b)[^;]*from\s+["'](?:katex|shiki|mermaid)(?:\/|["'])/mu,
    );
  }
  assert.match(loader, /import\(\s*["']katex["']\s*\)/u);
  assert.match(loader, /import\(\s*["']shiki\/core["']\s*\)/u);
  assert.match(loader, /import\(\s*["']mermaid["']\s*\)/u);
  assert.doesNotMatch(component, /dangerouslySetInnerHTML/u);
  assert.doesNotMatch(loader, /dangerouslySetInnerHTML/u);
});

test("QaMarkdown wires lazy extensions while preserving source fallbacks", async () => {
  const component = await readFile(`${sourceDir}qa-markdown.tsx`, "utf8");
  const css = await readFile(`${sourceDir}qa-markdown.css`, "utf8");
  assert.match(component, /renderKatex\(/u);
  assert.match(component, /highlightCodeTokens\(/u);
  assert.match(component, /renderMermaidSvg\(/u);
  assert.match(component, /new DOMParser\(\)\.parseFromString\(rendered/u);
  assert.doesNotMatch(component, /innerHTML/u);
  assert.match(component, /data-extension="katex-fallback"/u);
  assert.match(component, /data-extension="katex"/u);
  assert.match(component, /data-extension="shiki-fallback"/u);
  assert.match(component, /className="qa-shiki-token"/u);
  assert.match(component, /data-extension="mermaid" data-state="source-fallback"/u);
  assert.match(component, /className="qa-mermaid-image"/u);
  assert.match(component, /className="qa-code-fallback" data-state="unclosed"/u);
  assert.match(css, /\.qa-mermaid-image\s*\{/u);
  assert.match(css, /\.qa-katex\s+\.katex-display\s*\{/u);
  assert.match(css, /\.qa-shiki\s+\.qa-shiki-token\s*\{/u);
});

test("KaTeX options disable trust and keep accessible math output", () => {
  const inline = katexOptions(false);
  const block = katexOptions(true);
  assert.equal(inline.trust, false);
  assert.equal(inline.throwOnError, true);
  assert.equal(inline.output, "htmlAndMathml");
  assert.equal(inline.displayMode, false);
  assert.equal(block.displayMode, true);
  assert.equal(inline.globalGroup, false);
  assert.ok(Number.isFinite(inline.maxExpand));
  assert.ok(Number.isFinite(inline.maxSize));
});

test("KaTeX validates expressions and renders safe accessible markup", async () => {
  assert.equal(validateKatexExpression("E=mc^2"), true);
  assert.equal(validateKatexExpression(""), false);
  assert.equal(validateKatexExpression("\\href{javascript:alert(1)}{x}"), false);
  assert.equal(validateKatexExpression("\\includegraphics{https://evil.test/a.png}"), false);
  const rendered = await renderKatex("E=mc^2", false);
  assert.ok(rendered);
  assert.match(rendered.html, /<math\b/u);
  assert.match(rendered.html, /class="katex"/u);
  assert.equal(validateKatexHtml(rendered.html), true);
  assert.doesNotMatch(rendered.html, /<a\b|onerror=|javascript:/u);
  const radical = await renderKatex("\\sqrt{x^2+1}", false);
  assert.ok(radical);
  assert.equal(validateKatexHtml(radical.html), true);
  assert.match(radical.html, /<svg\b/u);
  const escapedText = await renderKatex("\\text{<script>alert(1)</script>}", false);
  assert.ok(escapedText);
  assert.equal(validateKatexHtml(escapedText.html), true);
  assert.doesNotMatch(escapedText.html, /<script/u);
  assert.equal(await renderKatex("\\href{javascript:alert(1)}{x}", false), null);
  assert.equal(await renderKatex("\\frac{1}{", false), null);
});

test("KaTeX HTML validation rejects active or unvalidated markup", () => {
  for (const html of [
    "<script>alert(1)</script>",
    "<span><img src=x onerror=alert(1)></span>",
    '<span><a href="javascript:alert(1)">x</a></span>',
    '<span style="background:url(https://evil.test/x)">x</span>',
    '<span style="background:url(javascript:alert(1))">x</span>',
    '<span onclick="alert(1)">x</span>',
    "<math><mtext><script>alert(1)</script></mtext></math>",
    '<iframe srcdoc="<script>alert(1)</script>"></iframe>',
    "<!DOCTYPE html><span>x</span>",
    "<span><style>@import url(https://evil.test/x)</style></span>",
    "<span><svg><foreignObject><div>x</div></foreignObject></svg></span>",
    "<span><span>x</span>",
    "<span>x</span></span>",
  ]) {
    assert.equal(validateKatexHtml(html), false, html);
  }
  assert.equal(validateKatexHtml('<span class="katex"><math><mi>x</mi></math></span>'), true);
});

test("Shiki maps aliases and returns plain tokens instead of HTML", async () => {
  assert.equal(normalizeShikiLanguage("ts"), "typescript");
  assert.equal(normalizeShikiLanguage("js"), "javascript");
  assert.equal(normalizeShikiLanguage("py"), "python");
  assert.equal(normalizeShikiLanguage("sh"), "bash");
  assert.equal(normalizeShikiLanguage("unknown-language"), undefined);
  assert.equal(safeShikiColor("#D73A49"), "#D73A49");
  assert.equal(safeShikiColor("url(javascript:alert(1))"), undefined);
  assert.equal(safeShikiColor("red; background:url(https://evil.test)"), undefined);
  const code = 'const text = "<img src=x onerror=alert(1)>";\n// comment\n';
  const lines = await highlightCodeTokens(code, "ts");
  assert.ok(lines);
  assert.equal(lines.map((line) => line.map((token) => token.content).join("")).join("\n"), code);
  assert.ok(lines.some((line) => line.some((token) => token.color)));
  assert.ok(lines.every((line) => line.every((token) => !token.content.includes("<span"))));
  assert.equal(await highlightCodeTokens("<b>x</b>", "nope"), null);
});

test("Mermaid configuration is strict and rejects user overrides", () => {
  const config = mermaidSecurityConfig();
  assert.equal(config.securityLevel, "stricter");
  assert.equal(config.startOnLoad, false);
  assert.equal(config.suppressErrorRendering, true);
  assert.equal(config.imageLabels, false);
  assert.deepEqual(config.linkSchemes, []);
  assert.ok(config.limits && typeof config.limits === "object");
});

test("Mermaid source rejects directives, callbacks, links and external schemes", () => {
  assert.equal(validateMermaidSource("graph TD; A-->B"), true);
  assert.equal(validateMermaidSource(""), false);
  assert.equal(
    validateMermaidSource('%%{init: {"securityLevel":"loose"}}%%\ngraph TD; A-->B'),
    false,
  );
  assert.equal(
    validateMermaidSource("---\nconfig:\n  securityLevel: loose\n---\ngraph TD; A-->B"),
    false,
  );
  assert.equal(validateMermaidSource("graph TD; A-->B; click A call alert(1)"), false);
  assert.equal(validateMermaidSource('graph TD; A-->B; click A href "https://evil.test"'), false);
  assert.equal(validateMermaidSource("graph TD; A-->B; click A javascript:alert(1)"), false);
  assert.equal(validateMermaidSource(`graph TD; A["${"x".repeat(13000)}"]`), false);
});

test("Mermaid SVG validation rejects active content and external resources", () => {
  const active = [
    "<svg><script>alert(1)</script></svg>",
    '<svg><foreignObject><div xmlns="http://www.w3.org/1999/xhtml">x</div></foreignObject></svg>',
    '<svg onload="alert(1)"><path d="M0 0"/></svg>',
    '<svg><a href="javascript:alert(1)"><text>x</text></a></svg>',
    '<svg><image href="https://evil.test/x.png"/></svg>',
    '<svg><path style="fill:url(https://evil.test/x)" d="M0 0"/></svg>',
    "<svg><style>@import url(https://evil.test/x.css);</style></svg>",
    "<!DOCTYPE svg><svg><g></g></svg>",
    "<svg><g></svg>",
    "<div><svg></svg></div>",
  ];
  for (const svg of active) assert.equal(validateMermaidSvg(svg), false, svg);
  assert.equal(
    validateMermaidSvg('<svg xmlns="http://www.w3.org/2000/svg"><g><path d="M0 0"/></g></svg>'),
    true,
  );
});

test("Mermaid renders valid sources to a safe image data URL and falls back on failure", async () => {
  const rendered = await renderMermaidSvg("graph TD; A-->B");
  assert.ok(rendered);
  assert.match(rendered.dataUrl, /^data:image\/svg\+xml;charset=utf-8,/u);
  assert.equal(validateMermaidSvg(rendered.svg), true);
  assert.doesNotMatch(rendered.svg, /<script|<foreignObject|<a[\s>]|onload=|href=/u);
  assert.equal(
    await renderMermaidSvg('%%{init: {"securityLevel":"loose"}}%%\ngraph TD; A-->B'),
    null,
  );
  assert.equal(await renderMermaidSvg("this is not mermaid"), null);
});
