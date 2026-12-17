import type { MaintenanceActionBody } from "./maintenance-types";

const uuidPattern = /^[a-f0-9]{8}(?:-[a-f0-9]{4}){3}-[a-f0-9]{12}$/iu;

export function accountIdFromInput(value: string): string | undefined {
  const trimmed = value.trim();
  return uuidPattern.test(trimmed) ? trimmed : undefined;
}

export function trimmedNote(value: string): string | undefined {
  const trimmed = value.trim();
  return trimmed === "" ? undefined : trimmed;
}

export function claimActionBody(expectedRevision: number): MaintenanceActionBody {
  return { action: "CLAIM", expectedRevision };
}

export function assignFallbackActionBody(
  expectedRevision: number,
  targetAccountId: string,
): MaintenanceActionBody {
  return { action: "ASSIGN_FALLBACK", expectedRevision, targetAccountId };
}

export function requestTransferActionBody(
  expectedRevision: number,
  targetAccountId: string,
): MaintenanceActionBody {
  return { action: "REQUEST_TRANSFER", expectedRevision, targetAccountId };
}

export function returnToPoolActionBody(expectedRevision: number): MaintenanceActionBody {
  return { action: "RETURN_TO_POOL", expectedRevision };
}

export function resolveTransferActionBody(
  action: "ACCEPT_TRANSFER" | "REJECT_TRANSFER" | "WITHDRAW_TRANSFER",
  expectedRevision: number,
  transferId: string,
): MaintenanceActionBody {
  switch (action) {
    case "ACCEPT_TRANSFER":
      return { action, expectedRevision, transferId };
    case "REJECT_TRANSFER":
      return { action, expectedRevision, transferId };
    case "WITHDRAW_TRANSFER":
      return { action, expectedRevision, transferId };
  }
}

export function updateProgressActionBody(
  expectedRevision: number,
  progress: string,
): MaintenanceActionBody {
  return { action: "UPDATE_PROGRESS", expectedRevision, progress };
}

export function completeActionBody(
  expectedRevision: number,
  conclusion: string,
): MaintenanceActionBody {
  return { action: "COMPLETE", expectedRevision, conclusion };
}
