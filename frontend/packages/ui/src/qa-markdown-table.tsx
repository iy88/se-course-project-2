import type { ReactNode } from "react";
import { tableSeparator } from "./qa-markdown-patterns";

export type TableBlockResult = {
  node: ReactNode;
  nextIndex: number;
};

export type InlineTextRenderer = (text: string, keyPrefix: string) => ReactNode[];

function splitTableRow(line: string): string[] {
  const trimmed = line.trim().replace(/^\|/u, "").replace(/\|$/u, "");
  const cells: string[] = [];
  let current = "";
  for (let index = 0; index < trimmed.length; index += 1) {
    const char = trimmed[index];
    if (char === "\\" && trimmed[index + 1] === "|") {
      current += "|";
      index += 1;
    } else if (char === "|") {
      cells.push(current.trim());
      current = "";
    } else {
      current += char;
    }
  }
  cells.push(current.trim());
  return cells;
}

type TableAlignment = "left" | "center" | "right" | undefined;

function tableAlignment(cell: string): TableAlignment {
  const left = cell.startsWith(":");
  const right = cell.endsWith(":");
  if (left && right) return "center";
  if (right) return "right";
  if (left) return "left";
  return undefined;
}

function collectTableRows(lines: string[], index: number): { rows: string[][]; cursor: number } {
  const rows: string[][] = [];
  let cursor = index + 2;
  while (
    cursor < lines.length &&
    (lines[cursor] ?? "").includes("|") &&
    (lines[cursor] ?? "").trim() !== ""
  ) {
    rows.push(splitTableRow(lines[cursor] ?? ""));
    cursor += 1;
  }
  return { rows, cursor };
}

function renderTableHeaderCells(
  header: string[],
  alignments: TableAlignment[],
  keyPrefix: string,
  blockIndex: number,
  renderInline: InlineTextRenderer,
): ReactNode[] {
  return header.map((cell, cellIndex) => (
    <th key={cellIndex} style={{ textAlign: alignments[cellIndex] }}>
      {renderInline(cell, `${keyPrefix}-th${blockIndex}-${cellIndex}`)}
    </th>
  ));
}

function renderTableBodyCells(
  header: string[],
  row: string[],
  rowIndex: number,
  alignments: TableAlignment[],
  keyPrefix: string,
  blockIndex: number,
  renderInline: InlineTextRenderer,
): ReactNode[] {
  return header.map((_, cellIndex) => (
    <td key={cellIndex} style={{ textAlign: alignments[cellIndex] }}>
      {renderInline(row[cellIndex] ?? "", `${keyPrefix}-td${blockIndex}-${rowIndex}-${cellIndex}`)}
    </td>
  ));
}

export function parseTableBlock(
  lines: string[],
  index: number,
  keyPrefix: string,
  blockIndex: number,
  renderInline: InlineTextRenderer,
): TableBlockResult | null {
  const line = lines[index] ?? "";
  if (!line.includes("|") || !tableSeparator.test(lines[index + 1] ?? "")) return null;
  const header = splitTableRow(line);
  const separator = splitTableRow(lines[index + 1] ?? "");
  const alignments = separator.map(tableAlignment);
  const { rows, cursor } = collectTableRows(lines, index);
  const node = (
    <div className="qa-table-wrap" role="region" aria-label="表格" tabIndex={0}>
      <table>
        <thead>
          <tr>{renderTableHeaderCells(header, alignments, keyPrefix, blockIndex, renderInline)}</tr>
        </thead>
        <tbody>
          {rows.map((row, rowIndex) => (
            <tr key={rowIndex}>
              {renderTableBodyCells(
                header,
                row,
                rowIndex,
                alignments,
                keyPrefix,
                blockIndex,
                renderInline,
              )}
            </tr>
          ))}
        </tbody>
      </table>
    </div>
  );
  return { node, nextIndex: cursor };
}
