import type { MaintenanceActionBody, MaintenanceEvent, MaintenanceItem } from "./maintenance-types";

export const maintenanceDispositionLabels: Record<MaintenanceItem["disposition"], string> = {
  SHARED_POOL: "共享池",
  ADMIN_PENDING: "管理员兜底",
  ASSIGNED: "处理中",
};

const eventActionLabels: Record<string, string> = {
  CREATED: "创建事项",
  CLAIMED: "接手事项",
  ADMIN_ASSIGNED: "管理员指派",
  TRANSFER_REQUESTED: "发起移交",
  TRANSFER_ACCEPTED: "接受移交",
  TRANSFER_REJECTED: "拒绝移交",
  TRANSFER_WITHDRAWN: "撤回移交",
  TRANSFER_AUTO_CLOSED: "自动关闭移交",
  RETURNED_TO_POOL: "退回共享池",
  RETURNED_TO_ADMIN: "退回管理员兜底",
  ASSIGNEE_INELIGIBLE: "负责人资格失效",
  POOL_RECIPIENT_ADDED: "新增共享池接收人",
  PROGRESS_UPDATED: "更新进展",
  COMPLETED: "办结事项",
};

export function maintenanceDispositionLabel(value: MaintenanceItem["disposition"]): string {
  return maintenanceDispositionLabels[value] ?? "归属待确认";
}

export function maintenanceQueueStateLabel(
  item: Pick<MaintenanceItem, "status" | "disposition" | "pendingTransfer">,
): string {
  if (item.status === "CLOSED") return "已办结";
  const base = maintenanceDispositionLabel(item.disposition);
  return item.pendingTransfer ? `${base}（待确认移交）` : base;
}

export function maintenanceEventActionLabel(action: string): string {
  return Object.hasOwn(eventActionLabels, action) ? eventActionLabels[action] : "事项更新";
}

const systemReasons = new Map([
  ["ASSIGNEE_INELIGIBLE", "原负责人已不再具备维护资格"],
  ["TARGET_INELIGIBLE", "移交对象已不再具备维护资格"],
  ["ASSIGNEE_CHANGED", "事项负责人已变更"],
  ["ITEM_CLOSED", "事项已办结"],
  ["RETURNED_TO_POOL", "课程已有合格维护人，可在共享池接手"],
  ["RETURNED_TO_ADMIN", "课程暂无合格维护人，需由管理员处理"],
  ["POOL_RECIPIENT_ADDED", "课程新增了可接手事项的维护人"],
]);

export function maintenanceEventReason(
  event: Pick<MaintenanceEvent, "actorType" | "action" | "reason">,
) {
  if (!event.reason) return null;
  if (event.actorType !== "SYSTEM" && event.action !== "TRANSFER_AUTO_CLOSED") return event.reason;
  return (
    systemReasons.get(event.reason) ??
    (/^[A-Z][A-Z0-9_]*$/u.test(event.reason) ? null : event.reason)
  );
}

const dateTimeFormat = new Intl.DateTimeFormat("zh-CN", {
  dateStyle: "medium",
  timeStyle: "short",
});

export function formatMaintenanceDateTime(value: string | null | undefined): string {
  if (!value) return "—";
  const date = new Date(value);
  return Number.isNaN(date.getTime()) ? value : dateTimeFormat.format(date);
}

const maintenanceSuccessMessages: Record<MaintenanceActionBody["action"], string> = {
  CLAIM: "已接手该事项。",
  ASSIGN_FALLBACK: "已指派教师处理该事项。",
  REQUEST_TRANSFER: "已发起指定移交。",
  ACCEPT_TRANSFER: "已接受移交。",
  REJECT_TRANSFER: "已拒绝移交。",
  WITHDRAW_TRANSFER: "已撤回移交。",
  RETURN_TO_POOL: "已退回共享池。",
  UPDATE_PROGRESS: "已更新处理进展。",
  COMPLETE: "已办结该事项。",
};

export const defaultMaintenanceSuccessMessage = (action: MaintenanceActionBody["action"]): string =>
  maintenanceSuccessMessages[action];
