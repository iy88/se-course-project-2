import type { AccountOption } from "./account-picker";

export type MaintenanceAccount = {
  accountId: string;
  displayName: string;
};

export type MaintenanceActionName =
  | "CLAIM"
  | "ASSIGN_FALLBACK"
  | "REQUEST_TRANSFER"
  | "ACCEPT_TRANSFER"
  | "REJECT_TRANSFER"
  | "WITHDRAW_TRANSFER"
  | "RETURN_TO_POOL"
  | "UPDATE_PROGRESS"
  | "COMPLETE";

export type MaintenanceTransfer = {
  transferId: string;
  targetAccountId: string;
  targetDisplayName: string;
  requestedAt?: string;
};

export type MaintenanceItem = {
  itemId: string;
  courseId: string;
  courseName: string;
  sourceReviewRequestId: string;
  requirement: string;
  disposition: "SHARED_POOL" | "ADMIN_PENDING" | "ASSIGNED";
  status: "OPEN" | "CLOSED";
  assignee?: MaintenanceAccount | null;
  revision: number;
  progress?: string | null;
  conclusion?: string | null;
  pendingTransfer?: MaintenanceTransfer | null;
  transferCandidates: readonly AccountOption[];
  allowedActions: readonly MaintenanceActionName[];
  createdAt: string;
  updatedAt: string;
  closedAt?: string | null;
};

export type MaintenanceEvent = {
  seq: number;
  occurredAt: string;
  actorType: "USER" | "SYSTEM";
  actor?: MaintenanceAccount | null;
  action: string;
  fromAssignee?: MaintenanceAccount | null;
  toAssignee?: MaintenanceAccount | null;
  transferId?: string | null;
  targetUser?: MaintenanceAccount | null;
  reason?: string | null;
  progress?: string | null;
  conclusion?: string | null;
};

export type MaintenanceActionBody =
  | { action: "CLAIM"; expectedRevision: number }
  | { action: "ASSIGN_FALLBACK"; expectedRevision: number; targetAccountId: string }
  | { action: "REQUEST_TRANSFER"; expectedRevision: number; targetAccountId: string }
  | { action: "ACCEPT_TRANSFER"; expectedRevision: number; transferId: string }
  | { action: "REJECT_TRANSFER"; expectedRevision: number; transferId: string }
  | { action: "WITHDRAW_TRANSFER"; expectedRevision: number; transferId: string }
  | { action: "RETURN_TO_POOL"; expectedRevision: number }
  | { action: "UPDATE_PROGRESS"; expectedRevision: number; progress: string }
  | { action: "COMPLETE"; expectedRevision: number; conclusion: string };
