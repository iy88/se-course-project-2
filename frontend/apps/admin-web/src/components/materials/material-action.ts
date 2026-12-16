import { ApiError } from "@project2/api-client";
import { FormProblem } from "@project2/account-ui";
import { apiErrorMessage } from "../../messages";

/** Turns any failure into one operator-facing sentence, keeping published codes meaningful. */
export function describe(error: unknown): string {
  if (error instanceof ApiError) return apiErrorMessage(error);
  if (error instanceof FormProblem) return error.message;
  if (error instanceof Error && error.message !== "") return error.message;
  return "操作未完成，请重试。";
}

/**
 * `useAction` reports whatever the operation throws, so material failures are re-thrown as a form
 * problem carrying the mapped sentence instead of the generic fallback.
 */
export async function materialAction(operation: () => Promise<string | void>) {
  try {
    return await operation();
  } catch (error) {
    throw new FormProblem(describe(error));
  }
}
