import { visitErrorMessage } from "../../messages";
import type { VisitState } from "../../hooks/use-learning-visit";

type Props = {
  state: VisitState;
  onRetry: () => void;
};

/** A failed confirmation stays visible and retryable; the shell owns the 401 case. */
export function VisitNotice({ state, onRetry }: Props) {
  if (state.status !== "failed") return null;
  return (
    <div className="notice notice-error" role="alert">
      {visitErrorMessage(state.error)}
      <button type="button" className="link-button" onClick={onRetry}>
        重试
      </button>
    </div>
  );
}
