import type { MaintenanceItem } from "./maintenance-types";

export type MaintenanceActionSelection = {
  showAccept: boolean;
  showReject: boolean;
  showWithdraw: boolean;
  showRequest: boolean;
  showClaim: boolean;
  showAssign: boolean;
  showReturn: boolean;
  showProgress: boolean;
  showComplete: boolean;
  staleInvitation: boolean;
  hasHandlingActions: boolean;
  hasTransferActions: boolean;
  hasAnyAction: boolean;
  currentTransferId: string | undefined;
};

const uuidPattern = /^[a-f0-9]{8}(?:-[a-f0-9]{4}){3}-[a-f0-9]{12}$/iu;

function matchesOriginalTransfer(
  item: MaintenanceItem,
  transferScoped: boolean,
  originalTransferId: string | undefined,
): boolean {
  if (!transferScoped) return true;
  const pending = item.pendingTransfer ?? null;
  const original = typeof originalTransferId === "string" ? originalTransferId : undefined;
  return original !== undefined && uuidPattern.test(original) && pending?.transferId === original;
}

export function selectMaintenanceActions(
  item: MaintenanceItem,
  transferScoped: boolean,
  originalTransferId: string | undefined,
): MaintenanceActionSelection {
  const allowed = (action: string) => item.allowedActions.includes(action);
  const pending = item.pendingTransfer ?? null;
  const matchesOriginal = matchesOriginalTransfer(item, transferScoped, originalTransferId);
  const respondsToTransfer = pending !== null && matchesOriginal;
  const showAccept = allowed("ACCEPT_TRANSFER") && respondsToTransfer;
  const showReject = allowed("REJECT_TRANSFER") && respondsToTransfer;
  const original = typeof originalTransferId === "string" ? originalTransferId : undefined;
  const currentTransferId = transferScoped ? original : pending?.transferId;
  const showWithdraw =
    allowed("WITHDRAW_TRANSFER") &&
    respondsToTransfer &&
    typeof currentTransferId === "string" &&
    currentTransferId !== "";
  const showRequest = allowed("REQUEST_TRANSFER");
  const showClaim = allowed("CLAIM");
  const showAssign = allowed("ASSIGN_FALLBACK");
  const showReturn = allowed("RETURN_TO_POOL");
  const showProgress = allowed("UPDATE_PROGRESS");
  const showComplete = allowed("COMPLETE");
  const staleInvitation = transferScoped && !showAccept && !showReject;
  const handling = [showClaim, showAssign, showReturn, showProgress, showComplete];
  const transfers = [staleInvitation, showAccept, showReject, showWithdraw, showRequest];
  const anyActions = [...handling, showAccept, showReject, showWithdraw, showRequest];
  return {
    showAccept,
    showReject,
    showWithdraw,
    showRequest,
    showClaim,
    showAssign,
    showReturn,
    showProgress,
    showComplete,
    staleInvitation,
    hasHandlingActions: handling.some(Boolean),
    hasTransferActions: transfers.some(Boolean),
    hasAnyAction: anyActions.some(Boolean),
    currentTransferId,
  };
}
