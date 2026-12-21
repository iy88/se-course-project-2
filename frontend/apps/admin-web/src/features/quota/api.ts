import { ApiError } from "@project2/api-client";
import { useQuery } from "@tanstack/react-query";
import { api } from "../../api";
import { protectedQueryKey } from "../../identity";

export const quotaLabels = {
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
export type WindowUsage = {
  limit: number;
  settledCost: number;
  reservedCost: number;
  remainingCost: number;
  windowStartedAt: string | null;
  windowEndsAt: string | null;
};
export type Summary = {
  quotaState: QuotaState;
  lastConsumedAt: string | null;
  sevenDay: WindowUsage | null;
  fiveHour: WindowUsage | null;
};
export type Policy = {
  revision: number;
  sevenDayCostLimit: number;
  fiveHourCostLimit: number;
  pricingVersion: string;
  costUnit: "CREDIT";
  globalResetEpoch: number;
  updatedAt: string;
  updatedBy: { accountId: string; displayName: string } | null;
  source: string;
};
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
type Usage = {
  [Key in keyof typeof usageLabels]: Key extends "attempts" | "unknownUsageAttempts"
    ? number
    : number | null;
};
type Breakdown = { attempts: number; settledCost: number; rawUsage: Usage };
export type Detail = {
  accountId: string;
  quotaMode: string;
  policyRevision: number;
  globalResetEpoch: number;
  accountResetEpoch: number;
  sevenDay: WindowUsage;
  fiveHour: WindowUsage;
  rawUsage: Usage;
  debtCost: number;
  lastConsumedAt: string | null;
  usageByStage: (Breakdown & { stage: string })[];
  usageByModel: (Breakdown & { modelId: string; pricingVersion: string })[];
  recentResets: { resetId: string; scope: string; effectiveAt: string; reason: string }[];
};
export type Change =
  | { scope: "SELECTED"; accountIds: string[] }
  | { scope: "ALL" }
  | { scope: "POLICY" };
export type Receipt = {
  resetId?: string;
  globalResetEpoch: number;
  effectiveAt: string;
  affectedAccounts?: number | null;
  policy?: Policy;
};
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
export function submitChange(scope: Change["scope"], body: object, key: string) {
  const edit = scope === "POLICY";
  return api.request<Receipt>(edit ? policyPath : "/admin/llm-quota-resets", {
    method: edit ? "PUT" : "POST",
    headers: { "Idempotency-Key": key },
    body,
  });
}
const errors: Record<string, string> = {
  QUOTA_POLICY_REVISION_CONFLICT: "额度策略已更新，请重新核对后再提交。",
  ACCOUNT_SELECTION_STALE: "账号已变化，整批未重置。请刷新列表并重新选择。",
  QUOTA_LIMIT_INVALID: "请检查额度和计价版本。",
  QUOTA_RESET_CONFIRMATION_REQUIRED: "请填写原因和完整确认文字。",
  INPUT_INVALID: "请检查填写的内容。",
  IDEMPOTENCY_CONFLICT: "操作记录冲突，请重新核对。",
};
export function changeError(e: unknown) {
  if (e instanceof ApiError) {
    if (e.status === 403) return "没有管理额度的权限，请重新登录。";
    if (errors[e.code]) return errors[e.code];
    if (e.status === 409) return "记录已变化，请刷新后重试。";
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
