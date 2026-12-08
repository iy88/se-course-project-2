import type { components } from "@project2/api-client";

type EntryLimits = components["schemas"]["EntryContext"]["limits"];

/**
 * Entry limits travel as a loose key map, so every read is narrowed here instead of being cast at
 * each call site. A missing or malformed value falls back to the published default.
 */
export function limitOf(limits: EntryLimits | undefined, key: string, fallback: number): number {
  const value = limits?.[key];
  return typeof value === "number" && Number.isFinite(value) && value > 0 ? value : fallback;
}
