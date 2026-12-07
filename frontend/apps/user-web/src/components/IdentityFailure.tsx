import { identityErrorMessage } from "../messages";
import { RetryPanel } from "./StatusPanel";

/** The single place a failed identity check is explained and retried. */
export function IdentityFailure({ error, onRetry }: { error: unknown; onRetry: () => void }) {
  return (
    <RetryPanel title="无法确认登录状态" message={identityErrorMessage(error)} onRetry={onRetry} />
  );
}

export function PublicIdentityNotice({ error, onRetry }: { error: unknown; onRetry: () => void }) {
  return (
    <div className="notice notice-error app-notice" role="alert">
      {identityErrorMessage(error)}
      <button type="button" className="link-button" onClick={onRetry}>
        重试
      </button>
    </div>
  );
}
