const routingReasons = new Map([
  ["ADMIN_QUEUE", "等待管理员处理"],
  ["DISPUTE_ESCALATED", "提交人提出异议，已转交管理员复核"],
  ["NO_ELIGIBLE_MAINTAINER", "暂无合格维护人，已转交管理员处理"],
]);

// The API uses the same field for system routing codes and free-form assignment notes.
export function feedbackTransferReason(reason: string | null): string {
  if (!reason?.trim()) return "无";
  const key = reason.trim();
  return (
    routingReasons.get(key.toUpperCase()) ??
    (/^[A-Z][A-Z0-9]*(?:_[A-Z0-9]+)+$/u.test(key) ? "系统已调整分派" : reason)
  );
}

export function feedbackAuditOutcome(outcome: string): string {
  if (outcome.toUpperCase() === "APPROVED") return "已通过";
  if (outcome.toUpperCase() === "REJECTED") return "已驳回";
  return "审核结果待确认";
}
