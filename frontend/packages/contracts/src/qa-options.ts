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
export const QA_OPTIONS_VERSION_FALLBACK = "qa-generation-options-v1";

export const QA_THINKING_LEVEL_LABELS: Record<QaThinkingLevel, string> = {
  OFF: "关闭思考",
  LOW: "低",
  MEDIUM: "中",
  HIGH: "高",
};

/** Conservative fallback when a legacy QA-05 response has no capability projection. */
export const QA_GENERATION_CAPABILITIES_FALLBACK: QaGenerationCapabilities = {
  queryRewriteEnabledSupported: false,
  queryRewriteEnabledDefault: false,
  supportedThinkingLevels: [],
  defaultThinkingLevel: QA_PROVIDER_DEFAULT,
  optionsVersion: QA_OPTIONS_VERSION_FALLBACK,
};

export type QaGenerationOptionsDraft = {
  queryRewriteEnabled: boolean;
  thinkingLevel: QaThinkingLevel | null;
};

export function defaultGenerationOptionsDraft(): QaGenerationOptionsDraft {
  return { queryRewriteEnabled: false, thinkingLevel: null };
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
  const declared = capabilities ?? QA_GENERATION_CAPABILITIES_FALLBACK;
  const supported = new Set<string>(declared.supportedThinkingLevels);
  return QA_THINKING_LEVELS.filter((level) => supported.has(level));
}

export function normalizeOptionsForCapabilities(
  draft: QaGenerationOptionsDraft,
  capabilities: QaGenerationCapabilities | null | undefined,
): QaGenerationOptionsDraft {
  const effective = capabilities ?? QA_GENERATION_CAPABILITIES_FALLBACK;
  const levels = supportedThinkingLevels(effective);
  const thinkingLevel =
    draft.thinkingLevel !== null && levels.includes(draft.thinkingLevel)
      ? draft.thinkingLevel
      : null;
  return {
    queryRewriteEnabled: effective.queryRewriteEnabledSupported ? draft.queryRewriteEnabled : false,
    thinkingLevel,
  };
}

export function isGenerationOptionSupported(
  draft: QaGenerationOptionsDraft,
  capabilities: QaGenerationCapabilities | null | undefined,
): boolean {
  const effective = capabilities ?? QA_GENERATION_CAPABILITIES_FALLBACK;
  if (draft.queryRewriteEnabled && !effective.queryRewriteEnabledSupported) return false;
  if (draft.thinkingLevel === null) return true;
  return supportedThinkingLevels(effective).includes(draft.thinkingLevel);
}

export function thinkingLevelLabel(
  level: QaThinkingLevel | QaEffectiveThinkingLevel | null,
): string {
  if (level === null || level === QA_PROVIDER_DEFAULT) return "供应商默认";
  return QA_THINKING_LEVEL_LABELS[level];
}

export type QaGenerationOptionsSummary = {
  legacy: boolean;
  queryRewriteLabel: string;
  requestedThinkingLabel: string;
  effectiveThinkingLabel: string;
  version: string;
  differsFromRequested: boolean;
};

export function summarizeGenerationOptions(
  view: QaGenerationOptionsView | null | undefined,
): QaGenerationOptionsSummary {
  if (!view) {
    return {
      legacy: true,
      queryRewriteLabel: "未记录",
      requestedThinkingLabel: "未记录",
      effectiveThinkingLabel: "未记录",
      version: "",
      differsFromRequested: false,
    };
  }
  const requestedRewrite = view.requested.queryRewriteEnabled;
  const effectiveRewrite = view.effective.queryRewriteEnabled;
  const requestedThinking = view.requested.thinkingLevel ?? QA_PROVIDER_DEFAULT;
  return {
    legacy: false,
    queryRewriteLabel: effectiveRewrite ? "开启" : "关闭",
    requestedThinkingLabel: thinkingLevelLabel(requestedThinking),
    effectiveThinkingLabel: thinkingLevelLabel(view.effective.thinkingLevel),
    version: view.version,
    differsFromRequested:
      requestedRewrite !== effectiveRewrite || requestedThinking !== view.effective.thinkingLevel,
  };
}

export function isUnsupportedOptionError(error: unknown): boolean {
  if (error === null || typeof error !== "object") return false;
  const code = (error as { code?: unknown }).code;
  return code === "QA_MODEL_OPTION_UNSUPPORTED";
}
