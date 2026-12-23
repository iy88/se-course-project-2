import type { components } from "./generated";

type Schemas = components["schemas"];

export type QaThinkingLevel = Schemas["QaThinkingLevel"];
export type QaEffectiveThinkingLevel = Schemas["QaEffectiveThinkingLevel"];
export type QaGenerationOptionsRequest = Schemas["QaGenerationOptionsRequest"];
export type QaRequestedGenerationOptions = Schemas["QaRequestedGenerationOptions"];
export type QaEffectiveGenerationOptions = Schemas["QaEffectiveGenerationOptions"];
export type QaGenerationOptionsView = Schemas["QaGenerationOptionsView"];
export type QaGenerationCapabilities = Schemas["QaGenerationCapabilities"];

export const QA_THINKING_LEVELS = ["OFF", "LOW", "MEDIUM", "HIGH"] as const;
export const QA_PROVIDER_DEFAULT = "PROVIDER_DEFAULT" as const;

export const QA_THINKING_LEVEL_LABELS: Record<QaThinkingLevel, string> = {
  OFF: "关闭思考",
  LOW: "低",
  MEDIUM: "中",
  HIGH: "高",
};

export type QaGenerationOptionsDraft = {
  queryRewriteEnabled: boolean;
  thinkingLevel: QaThinkingLevel | null;
};

export function defaultGenerationOptionsDraft(): QaGenerationOptionsDraft {
  return { queryRewriteEnabled: false, thinkingLevel: "MEDIUM" };
}

/** Normalizes the editor draft into the optional QA-02 `options` payload. */
export function generationOptionsRequest(
  draft: QaGenerationOptionsDraft | null | undefined,
): QaGenerationOptionsRequest {
  const queryRewriteEnabled = draft?.queryRewriteEnabled === true;
  const thinkingLevel = draft?.thinkingLevel ?? undefined;
  return {
    queryRewriteEnabled,
    ...(thinkingLevel === undefined ? {} : { thinkingLevel }),
  };
}

/** Never exposes a level the backend did not declare as verified for the model. */
export function supportedThinkingLevels(
  capabilities: QaGenerationCapabilities | null | undefined,
): QaThinkingLevel[] {
  if (!capabilities) return [];
  const supported = new Set<string>(capabilities.supportedThinkingLevels);
  return QA_THINKING_LEVELS.filter((level) => supported.has(level));
}

export function normalizeOptionsForCapabilities(
  draft: QaGenerationOptionsDraft,
  capabilities: QaGenerationCapabilities | null | undefined,
): QaGenerationOptionsDraft {
  const levels = supportedThinkingLevels(capabilities);
  const configuredDefault = capabilities?.defaultThinkingLevel;
  const fallback =
    configuredDefault && levels.includes(configuredDefault) ? configuredDefault : null;
  const thinkingLevel =
    draft.thinkingLevel !== null && levels.includes(draft.thinkingLevel)
      ? draft.thinkingLevel
      : fallback;
  return {
    queryRewriteEnabled: capabilities?.queryRewriteEnabledSupported
      ? draft.queryRewriteEnabled
      : false,
    thinkingLevel,
  };
}

export function isGenerationOptionSupported(
  draft: QaGenerationOptionsDraft,
  capabilities: QaGenerationCapabilities | null | undefined,
): boolean {
  if (draft.queryRewriteEnabled && !capabilities?.queryRewriteEnabledSupported) return false;
  const level = draft.thinkingLevel ?? capabilities?.defaultThinkingLevel;
  return level !== undefined && supportedThinkingLevels(capabilities).includes(level);
}

export function thinkingLevelLabel(
  level: QaThinkingLevel | QaEffectiveThinkingLevel | null,
): string {
  if (level === null || level === QA_PROVIDER_DEFAULT) return "供应商默认";
  return QA_THINKING_LEVEL_LABELS[level];
}
