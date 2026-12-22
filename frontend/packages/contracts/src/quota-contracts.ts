import type { components } from "./generated";

type Schemas = components["schemas"];

export type AdminQuotaState = Schemas["AdminQuotaState"];
export type AdminQuotaWindow = Schemas["AdminQuotaWindow"];
export type AdminAccountQuotaSummary = Schemas["AdminAccountQuotaSummary"];
export type AccountQuotaDetail = Schemas["AccountQuotaDetail"];
export type LlmQuotaPolicyView = Schemas["LLMQuotaPolicyView"];
export type LlmQuotaPolicyUpdateRequest = Schemas["LLMQuotaPolicyUpdateRequest"];
export type LlmQuotaPolicyUpdateResult = Schemas["LLMQuotaPolicyUpdateResult"];
export type LlmQuotaResetRequest = Schemas["LLMQuotaResetRequest"];
export type LlmQuotaResetReceipt = Schemas["LLMQuotaResetReceipt"];
export type LlmQuotaSelectedAccount = {
  accountId: string;
  expectedAccountResetEpoch: number;
};

/**
 * Canonical input for the SELECTED reset idempotency fingerprint:
 * scope, sorted (accountId, expectedAccountResetEpoch) pairs,
 * expectedPolicyRevision, expectedGlobalResetEpoch and reason.
 */
export function quotaResetFingerprintInput(request: LlmQuotaResetRequest) {
  if (request.scope === "ALL") {
    return {
      scope: "ALL" as const,
      expectedPolicyRevision: request.expectedPolicyRevision,
      reason: request.reason,
      confirmation: request.confirmation,
    };
  }
  const selectedAccounts = [...(request.selectedAccounts ?? [])]
    .map((item) => ({
      accountId: item.accountId,
      expectedAccountResetEpoch: item.expectedAccountResetEpoch,
    }))
    .sort((left, right) => left.accountId.localeCompare(right.accountId));
  return {
    scope: "SELECTED" as const,
    selectedAccounts,
    expectedPolicyRevision: request.expectedPolicyRevision,
    expectedGlobalResetEpoch: request.expectedGlobalResetEpoch,
    reason: request.reason,
  };
}
