import type { RefObject } from "react";
import type { Change, ChangeRequest } from "./api";

export function QuotaFormActions({
  pending,
  review,
  blocked,
  scope,
  cancelRef,
  onClose,
  onReload,
  onBack,
}: {
  pending: boolean;
  review?: ChangeRequest;
  blocked: boolean;
  scope: Change["scope"];
  cancelRef: RefObject<HTMLButtonElement | null>;
  onClose: () => void;
  onReload: () => void;
  onBack: () => void;
}) {
  return (
    <div className="confirm-dialog-actions">
      <button className="button" ref={cancelRef} type="button" disabled={pending} onClick={onClose}>
        取消
      </button>
      {blocked ? (
        <button className="button" type="button" onClick={onReload}>
          刷新后重新核对
        </button>
      ) : (
        <>
          {review ? (
            <button className="button" type="button" disabled={pending} onClick={onBack}>
              返回修改
            </button>
          ) : null}
          <button
            className={review ? "button button-danger" : "button button-primary"}
            type="submit"
            disabled={pending}
          >
            {submitLabel(pending, Boolean(review), scope)}
          </button>
        </>
      )}
    </div>
  );
}

function submitLabel(pending: boolean, review: boolean, scope: Change["scope"]) {
  if (pending) return "正在提交…";
  if (!review) return "下一步";
  return scope === "POLICY" ? "确认更新并重置" : "确认重置";
}
