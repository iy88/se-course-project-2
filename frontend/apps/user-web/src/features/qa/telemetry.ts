/** Fixed-name browser marks only; never include content, object keys or request identifiers. */
export function markQaPerformance(name: string): void {
  if (typeof performance === "undefined") return;
  try {
    performance.mark(`qa:${name}`);
  } catch {
    // Browsers can disable the performance timeline; sampling is non-critical.
  }
}

export function measureQaPerformance(name: string, start: string, end: string): void {
  if (typeof performance === "undefined") return;
  try {
    performance.measure(`qa:${name}`, `qa:${start}`, `qa:${end}`);
    performance.clearMarks(`qa:${start}`);
    performance.clearMarks(`qa:${end}`);
  } catch {
    // A missing start mark means this sample is incomplete; drop it instead of inventing a value.
  }
}
