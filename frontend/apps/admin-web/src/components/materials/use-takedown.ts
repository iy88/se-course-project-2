import { useState } from "react";
import { ApiError } from "@project2/api-client";
import type { MaterialOpenTakedown, MaterialTakedownImpact } from "@project2/api-client/material";
import { FormProblem } from "@project2/account-ui";
import { api } from "../../api";
import { describe } from "./material-action";

const impactChangedCodes = ["IMPACT_CHANGED", "TAKEDOWN_TARGET_CHANGED"];

function changedImpact(error: unknown): boolean {
  return error instanceof ApiError && impactChangedCodes.includes(error.code);
}

/** Impact snapshot, confirmation and stale handling shared by the takedown request actions. */
export function useTakedownImpact(
  materialId: string | undefined,
  request: MaterialOpenTakedown | null,
) {
  const [impact, setImpact] = useState<MaterialTakedownImpact | undefined>(undefined);
  const [confirmed, setConfirmed] = useState(false);
  const [stale, setStale] = useState(false);

  function reset() {
    setImpact(undefined);
    setConfirmed(false);
    setStale(false);
  }

  function acceptNew(next: MaterialTakedownImpact) {
    setImpact(next);
    setConfirmed(false);
    setStale(false);
  }

  async function refresh() {
    if (materialId === undefined || request === null) return;
    try {
      setImpact(await api.materials.getMaterialTakedownImpact(materialId, request.requestId));
    } catch (error) {
      throw new FormProblem(describe(error));
    }
  }

  /** A changed impact clears the confirmation and asks the operator to read it again. */
  async function run(operation: () => Promise<string | void>) {
    try {
      return await operation();
    } catch (error) {
      if (changedImpact(error)) {
        setStale(true);
        setConfirmed(false);
        setImpact(undefined);
        await refresh();
      }
      throw new FormProblem(describe(error));
    }
  }

  return { impact, confirmed, stale, reset, acceptNew, refresh, run, setConfirmed, setStale };
}
