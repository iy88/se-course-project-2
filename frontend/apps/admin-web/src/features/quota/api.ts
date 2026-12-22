import { ApiError } from "@project2/api-client";
import type {
  AccountQuotaDetail,
  AdminAccountQuotaSummary,
  AdminQuotaWindow,
  LlmQuotaPolicyUpdateRequest,
  LlmQuotaPolicyUpdateResult,
  LlmQuotaPolicyView,
  LlmQuotaResetReceipt,
  LlmQuotaResetRequest,
  LlmQuotaSelectedAccount,
} from "@project2/api-client";
import { useQuery } from "@tanstack/react-query";
import { api } from "../../api";
import { protectedQueryKey } from "../../identity";

export const quotaLabels: Record<AdminAccountQuotaSummary["quotaState"], string> = {
  UNSTARTED: "未开始",
  ACTIVE: "使用中",
  FIVE_HOUR_EXHAUSTED: "5 小时已用完",
  SEVEN_DAY_EXHAUSTED: "7 天已用完",
  BOTH_EXHAUSTED: "两窗已用完",
  DEBT: "已超额",
  EXEMPT: "豁免",
};
export type QuotaState = keyof typeof quotaLabels;
export const quotaStates = Object.keys(quotaLabels) as QuotaState[];
export type WindowUsage = AdminQuotaWindow;
export type Summary = AdminAccountQuotaSummary;
export type Policy = LlmQuotaPolicyView;
export const usageLabels = {
  attempts: "调用次数",
  unknownUsageAttempts: "用量未知次数",
  totalTokens: "总 Token",
  inputTokens: "输入 Token",
  outputTokens: "输出 Token",
  imageInputs: "图片输入",
  embeddingTokens: "向量 Token",
  rerankQueries: "重排查询",
  rerankDocuments: "重排文档",
};
export type Detail = AccountQuotaDetail;
export type SelectedAccount = LlmQuotaSelectedAccount;
export type SelectionBaseline = {
  expectedPolicyRevision: number;
  expectedGlobalResetEpoch: number;
};
export type QuotaSelection = SelectionBaseline & {
  accounts: (SelectedAccount & { email: string })[];
};
export type Change =
  | ({
      scope: "SELECTED";
      selectedAccounts: SelectedAccount[];
    } & SelectionBaseline)
  | { scope: "ALL" }
  | { scope: "POLICY" };
export type ChangeRequest = LlmQuotaResetRequest | LlmQuotaPolicyUpdateRequest;
export type ChangeReceipt = LlmQuotaResetReceipt | LlmQuotaPolicyUpdateResult;
const policyPath = "/admin/llm-quota-policy";
export const quotaKey = protectedQueryKey("accounts", "quota");
export function usePolicy() {
  return useQuery({
    queryKey: [...quotaKey, "policy"],
    queryFn: () => api.request<Policy>(policyPath),
    retry: false,
    staleTime: 0,
    gcTime: 0,
  });
}
export function submitChange(
  scope: Change["scope"],
  body: ChangeRequest,
  key: string,
): Promise<ChangeReceipt> {
  const edit = scope === "POLICY";
  return api.request<ChangeReceipt>(edit ? policyPath : "/admin/llm-quota-resets", {
    method: edit ? "PUT" : "POST",
    headers: { "Idempotency-Key": key },
    body,
  });
}
const errors: Record<string, string> = {
  QUOTA_POLICY_REVISION_CONFLICT: "额度策略已更新，整批未生效。请刷新后重新核对并确认。",
  ACCOUNT_SELECTION_STALE: "所选账号或额度代次已变化，整批未生效。请刷新后重新核对并确认。",
  QUOTA_LIMIT_INVALID: "请检查额度和计价版本。",
  QUOTA_RESET_CONFIRMATION_REQUIRED: "请填写原因和完整确认文字。",
  INPUT_INVALID: "请检查填写的内容。",
  IDEMPOTENCY_CONFLICT: "操作记录冲突，请重新核对。",
};
export function changeError(e: unknown) {
  if (e instanceof ApiError) {
    if (e.status === 403) return "没有管理额度的权限，请重新登录。";
    if (errors[e.code]) return errors[e.code];
    if (e.status === 409) return "记录已变化，操作未生效。请刷新后重新核对。";
  }
  return "未能确认操作结果，请保持内容不变后重试。";
}
const format = new Intl.NumberFormat("zh-CN", { maximumFractionDigits: 12 });
export function amount(v: number | null | undefined) {
  return typeof v === "number" && Number.isFinite(v) ? format.format(v) : "未知";
}
const time = new Intl.DateTimeFormat("zh-CN", {
  timeZone: "Asia/Shanghai",
  year: "numeric",
  month: "2-digit",
  day: "2-digit",
  hour: "2-digit",
  minute: "2-digit",
  hour12: false,
});
export function dateText(v: string | null) {
  return v && Number.isFinite(Date.parse(v)) ? time.format(new Date(v)) : "—";
}
