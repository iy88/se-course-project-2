import { apiErrorMessage } from "../messages";

/**
 * Shown instead of guarded content when the identity check failed without an authentication
 * result. The entry stays closed until a retry succeeds, so a dependency failure never looks like
 * a valid administrator session.
 */
export function IdentityFailure({ error, onRetry }: { error: unknown; onRetry: () => void }) {
  return (
    <div className="status-panel" role="alert">
      <h2>暂时无法确认登录状态</h2>
      <p>{apiErrorMessage(error, "暂时无法确认登录状态，请重试。")}</p>
      <button type="button" className="button" onClick={onRetry}>
        重试
      </button>
    </div>
  );
}
