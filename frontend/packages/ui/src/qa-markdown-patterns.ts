export const citationLine = /^[ \t]*\[cite:([1-9][0-9]*(?:,[1-9][0-9]*)*)\][ \t]*$/u;
export const unorderedItem = /^\s*[-*+]\s+(.*)$/u;
export const orderedItem = /^\s*\d+[.)]\s+(.*)$/u;
export const tableSeparator = /^\s*\|?\s*:?-{3,}:?\s*(?:\|\s*:?-{3,}:?\s*)+\|?\s*$/u;
