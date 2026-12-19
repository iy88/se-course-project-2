import { useRef, useState, type Dispatch, type SetStateAction } from "react";
import type { MaintenanceActionBody, MaintenanceItem } from "./maintenance-types";

export type MaintenanceActionRunner = {
  busyAction: string | null;
  disabled: boolean;
  error: string | undefined;
  status: string | undefined;
  setError: Dispatch<SetStateAction<string | undefined>>;
  runAction: (label: string, body: MaintenanceActionBody, reset?: () => void) => Promise<void>;
};

export function useMaintenanceActionRunner({
  item,
  onAction,
  describeError,
  successMessage,
}: {
  item: MaintenanceItem;
  onAction: (body: MaintenanceActionBody, idempotencyKey: string) => Promise<void>;
  describeError: (error: unknown) => string;
  successMessage: (action: MaintenanceActionBody["action"]) => string;
}): MaintenanceActionRunner {
  const [busyAction, setBusyAction] = useState<string | null>(null);
  const [error, setError] = useState<string>();
  const [status, setStatus] = useState<string>();
  const attempt = useRef<{ signature: string; key: string } | null>(null);
  const busy = busyAction !== null;
  const disabled = busy || item.status !== "OPEN";

  function idempotencyKeyFor(body: MaintenanceActionBody): string {
    const signature = JSON.stringify(body);
    if (!attempt.current || attempt.current.signature !== signature) {
      attempt.current = { signature, key: crypto.randomUUID() };
    }
    return attempt.current.key;
  }

  async function runAction(
    label: string,
    body: MaintenanceActionBody,
    reset?: () => void,
  ): Promise<void> {
    if (busy) return;
    setError(undefined);
    setStatus(undefined);
    setBusyAction(label);
    try {
      await onAction(body, idempotencyKeyFor(body));
      attempt.current = null;
      setStatus(successMessage(body.action));
      reset?.();
    } catch (failure) {
      setError(describeError(failure));
    } finally {
      setBusyAction(null);
    }
  }

  return { busyAction, disabled, error, status, setError, runAction };
}
