export const draftTabIds = [
  "metadata",
  "structure",
  "taxonomy",
  "bindings",
  "practice",
  "review",
] as const;
export type DraftTab = (typeof draftTabIds)[number];

export function isDraftTab(value: unknown): value is DraftTab {
  return typeof value === "string" && (draftTabIds as readonly string[]).includes(value);
}
