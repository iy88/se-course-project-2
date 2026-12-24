const allowedScheme = /^(?:https?:|mailto:)/iu;

function hasDisallowedCharacters(value: string): boolean {
  for (const character of value) {
    const codePoint = character.codePointAt(0) ?? 0;
    if (codePoint <= 0x1f || codePoint === 0x7f || /\s/u.test(character)) return true;
  }
  return false;
}

/** Keeps editor links inside the same URI policy as the shared preview renderer. */
export function normalizeAllowedLinkTarget(raw: string | null | undefined): string | null {
  if (!raw) return null;
  const value = raw.trim();
  if (value === "" || hasDisallowedCharacters(value)) return null;
  if (allowedScheme.test(value)) return value;
  if (value.startsWith("/") && !value.startsWith("//")) return value;
  return null;
}

export function isAllowedLinkTarget(raw: string | null | undefined): boolean {
  return normalizeAllowedLinkTarget(raw) !== null;
}
