import { identityErrorMessage } from "../messages";
import { RetryPanel } from "./StatusPanel";

/** The single place a failed identity check is explained and retried. */
export function IdentityFailure({ error, onRetry }: { error: unknown; onRetry: () => void }) {
  return (
    <RetryPanel title="无法确认登录状态" message={identityErrorMessage(error)} onRetry={onRetry} />
  );
}
