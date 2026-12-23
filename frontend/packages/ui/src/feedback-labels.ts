const routingReasons = new Map([
  ["ADMIN_QUEUE", "等待管理员处理"],
  ["DISPUTE_ESCALATED", "提交人提出异议，已转交管理员复核"],
  ["NO_ELIGIBLE_MAINTAINER", "暂无合格维护人，已转交管理员处理"],
]);

// A person may type a note identical to a system code. Only unassigned items use routing codes.
export function feedbackTransferReason(reason: string | null, hasAssignee: boolean): string {
  if (!reason?.trim()) return "无";
  if (hasAssignee) return reason;
  return routingReasons.get(reason.trim().toUpperCase()) ?? "等待分派";
}

export function feedbackAuditOutcome(outcome: string): string {
  if (outcome.toUpperCase() === "APPROVED") return "已通过";
  if (outcome.toUpperCase() === "REJECTED") return "已驳回";
  return "审核结果待确认";
}
