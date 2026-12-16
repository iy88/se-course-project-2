import type { components } from "@project2/api-client";
import { materialSettings } from "../../../material-settings";

export type MaterialVersionStatus = components["schemas"]["MaterialVersionStatus"];

export const materialSections = ["workbench", "upload", "review", "takedown"] as const;
export type MaterialSection = (typeof materialSections)[number];

export const materialVersionStatuses: readonly MaterialVersionStatus[] = [
  "EDITING",
  "PENDING_REVIEW",
  "APPROVED_PENDING_PUBLICATION",
  "PUBLICATION_FAILED",
  "PUBLICATION_INVALIDATED",
  "AVAILABLE",
  "REJECTED",
  "WITHDRAWN",
  "SUPERSEDED",
  "OFF_SHELF",
];

export type MaterialSearch = {
  section: MaterialSection;
  page: number;
  size: number;
  keyword?: string;
  versionStatus?: MaterialVersionStatus;
  material?: string;
  queuePage: number;
};

function positiveInteger(value: unknown, fallback: number): number {
  const parsed = typeof value === "number" ? value : Number(value);
  return Number.isSafeInteger(parsed) && parsed > 0 ? parsed : fallback;
}

function oneOf<T extends string>(value: unknown, allowed: readonly T[]): T | undefined {
  return typeof value === "string" && (allowed as readonly string[]).includes(value)
    ? (value as T)
    : undefined;
}

function pageSize(value: unknown): number {
  const size = positiveInteger(value, materialSettings.pageSize);
  return materialSettings.pageSizes.includes(size) ? size : materialSettings.pageSize;
}

function text(value: unknown): string | undefined {
  return typeof value === "string" && value.trim() !== "" ? value.trim() : undefined;
}

function resourceId(value: unknown): string | undefined {
  return typeof value === "string" && /^[0-9a-f]{8}-(?:[0-9a-f]{4}-){3}[0-9a-f]{12}$/iu.test(value)
    ? value
    : undefined;
}

/**
 * Query-string form of the material workbench. The injected `/materials` route publishes no search
 * schema, so this parser is the only guard between the address and the request.
 */
export function parseMaterialSearch(search: Record<string, unknown>): MaterialSearch {
  return {
    section: oneOf(search.section, materialSections) ?? "workbench",
    page: positiveInteger(search.page, 1),
    size: pageSize(search.size),
    keyword: text(search.keyword),
    versionStatus: oneOf(search.versionStatus, materialVersionStatuses),
    material: resourceId(search.material),
    queuePage: positiveInteger(search.queuePage, 1),
  };
}
