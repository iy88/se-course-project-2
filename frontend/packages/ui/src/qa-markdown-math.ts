export function bracesBalanced(value: string): boolean {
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

const texSymbols: Array<[RegExp, string]> = [
  [/\\left|\\right/gu, ""],
  [/\\,|\\!|\\;|\\:/gu, ""],
  [/\\quad/gu, " "],
  [/\\alpha/gu, "α"],
  [/\\beta/gu, "β"],
  [/\\gamma/gu, "γ"],
  [/\\delta/gu, "δ"],
  [/\\theta/gu, "θ"],
  [/\\lambda/gu, "λ"],
  [/\\mu/gu, "μ"],
  [/\\pi/gu, "π"],
  [/\\sigma/gu, "σ"],
  [/\\omega/gu, "ω"],
  [/\\times/gu, "×"],
  [/\\cdot/gu, "·"],
  [/\\pm/gu, "±"],
  [/\\le/gu, "≤"],
  [/\\ge/gu, "≥"],
  [/\\neq/gu, "≠"],
  [/\\approx/gu, "≈"],
  [/\\infty/gu, "∞"],
  [/\\sum/gu, "∑"],
  [/\\int/gu, "∫"],
  [/\\to/gu, "→"],
  [/\\rightarrow/gu, "→"],
];

export function latexToReadable(expression: string): string {
  let value = expression.trim();
  let previous = "";
  while (value !== previous) {
    previous = value;
    value = value
      .replace(/\\frac\s*\{([^{}]*)\}\s*\{([^{}]*)\}/gu, "($1)/($2)")
      .replace(/\\sqrt\s*\{([^{}]*)\}/gu, "√($1)")
      .replace(/\\text\s*\{([^{}]*)\}/gu, "$1")
      .replace(/\\mathrm\s*\{([^{}]*)\}/gu, "$1");
  }
  for (const [pattern, replacement] of texSymbols) value = value.replace(pattern, replacement);
  return value.replace(/[{}]/gu, "").replace(/\s+/gu, " ").trim();
}

export function parseMathInline(
  text: string,
  index: number,
): { expression: string; end: number } | null {
  if (text[index] !== "$" || text[index + 1] === "$") return null;
  let cursor = index + 1;
  if (cursor >= text.length || /\s/u.test(text[cursor] ?? "")) return null;
  while (cursor < text.length) {
    if (text[cursor] === "\\") {
      cursor += 2;
      continue;
    }
    if (text[cursor] === "$") {
      const expression = text.slice(index + 1, cursor);
      if (expression === "" || /\s/u.test(expression.at(-1) ?? "")) return null;
      if (!bracesBalanced(expression)) return null;
      return { expression, end: cursor + 1 };
    }
    cursor += 1;
  }
  return null;
}
