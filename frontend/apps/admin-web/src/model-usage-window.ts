import type { ModelCallOutcome, ModelCallPurpose, ModelUsageFilters } from "./model-usage-api";

export const purposeOptions: readonly ModelCallPurpose[] = [
  "SEARCH_QUERY",
  "COURSE_INDEX",
  "MATERIAL_INDEX",
  "QA_PLAN",
  "QA_QUERY",
  "QA_RERANK",
  "QA_GENERATION",
  "QA_TITLE",
];

export const outcomeOptions: readonly ModelCallOutcome[] = [
  "PREPARED",
  "SUCCEEDED",
  "FAILED",
  "UNKNOWN",
];

export type ModelOption = {
  value: string;
  provider: string;
  model: string;
  label: string;
};

/** One provider+model pair has one stable option key, even when model IDs repeat across providers. */
export function modelOptionValue(provider: string, model: string): string {
  return JSON.stringify([provider, model]);
}

export function modelOptionLabel(provider: string, model: string): string {
  return `${model}（${provider}）`;
}

/** Raw form input; the page decides whether the window is usable. */
export type FilterInput = {
  from?: string;
  to?: string;
  provider?: string;
  model?: string;
  purpose?: ModelCallPurpose;
  outcome?: ModelCallOutcome;
};

// Queries and the rendered table use the same fixed offset as `formatDateTime`, so the window an
// operator types matches the timestamps they read back.
const windowOffset = "+08:00";
const windowPattern = /^\d{4}-\d{2}-\d{2}T\d{2}:\d{2}(?::\d{2})?$/u;
const windowFormatter = new Intl.DateTimeFormat("en-CA", {
  timeZone: "Asia/Shanghai",
  year: "numeric",
  month: "2-digit",
  day: "2-digit",
  hour: "2-digit",
  minute: "2-digit",
  hourCycle: "h23",
});

export function windowInputValue(iso: string): string {
  const date = new Date(iso);
  if (Number.isNaN(date.getTime())) return "";
  const parts: Record<string, string> = {};
  for (const part of windowFormatter.formatToParts(date)) {
    parts[part.type] = part.value;
  }
  return `${parts.year}-${parts.month}-${parts.day}T${parts.hour}:${parts.minute}`;
}

export function windowInputIso(value: FormDataEntryValue | null): string | undefined {
  const text = typeof value === "string" ? value.trim() : "";
  if (!windowPattern.test(text)) return undefined;
  const withSeconds = text.length === 16 ? `${text}:00` : text;
  const date = new Date(`${withSeconds}${windowOffset}`);
  return Number.isNaN(date.getTime()) ? undefined : date.toISOString();
}

/** Default window: the last 24 hours, ending now. */
export function defaultWindow(): ModelUsageFilters {
  const to = new Date();
  return {
    from: new Date(to.getTime() - 24 * 60 * 60 * 1000).toISOString(),
    to: to.toISOString(),
  };
}

export function textField(value: FormDataEntryValue | null): string | undefined {
  const text = typeof value === "string" ? value.trim() : "";
  return text === "" ? undefined : text;
}

export function selectField<T extends string>(
  value: FormDataEntryValue | null,
  allowed: readonly T[],
): T | undefined {
  return typeof value === "string" && (allowed as readonly string[]).includes(value)
    ? (value as T)
    : undefined;
}
