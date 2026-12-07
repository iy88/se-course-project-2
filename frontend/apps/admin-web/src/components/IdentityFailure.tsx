import { apiErrorMessage } from "../messages";

/**
 * Shown instead of guarded content when the identity check failed without an authentication
 * result. The entry stays closed until a retry succeeds, so a dependency failure never looks like
 * a valid administrator session.
 */
export function IdentityFailure({ error, onRetry }: { error: unknown; onRetry: () => void }) {
  return (
    <div className="status-panel" role="alert">
      <h2>身份服务暂不可用</h2>
      <p>{apiErrorMessage(error, "身份服务暂不可用，请重试。")}</p>
      <button type="button" className="button" onClick={onRetry}>
        重试
      </button>
    </div>
  );
}
