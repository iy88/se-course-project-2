import { useQueryClient } from "@tanstack/react-query";
import { useBlocker } from "@tanstack/react-router";
import { useCallback, useEffect, useRef } from "react";
import { identityQueryKey, type Identity } from "../../identity";

/** Confirms in-app route changes while the section editor holds unsaved body or references. */
export function useUnsavedSectionGuard(dirty: boolean) {
  const queryClient = useQueryClient();
  const shouldBlock = useCallback(() => {
    const identity = queryClient.getQueryData<Identity | null>(identityQueryKey);
    return dirty && identity !== null && identity !== undefined;
  }, [dirty, queryClient]);
  return useBlocker({
    shouldBlockFn: shouldBlock,
    enableBeforeUnload: dirty,
    disabled: !dirty,
    withResolver: true,
  });
}

export function UnsavedChangesDialog({
  onCancel,
  onConfirm,
  description = "切换小节或离开页面后，未保存的正文和资料引用将丢失。",
}: {
  onCancel: () => void;
  onConfirm: () => void;
  description?: string;
}) {
  const cancelRef = useRef<HTMLButtonElement>(null);

  useEffect(() => {
    cancelRef.current?.focus();
    function handleKey(event: KeyboardEvent) {
      if (event.key === "Escape") {
        event.preventDefault();
        onCancel();
      }
    }
    document.addEventListener("keydown", handleKey);
    return () => document.removeEventListener("keydown", handleKey);
  }, [onCancel]);

  return (
    <div className="picker-backdrop">
      <section
        className="picker-dialog"
        role="dialog"
        aria-modal="true"
        aria-labelledby="unsaved-changes-heading"
        aria-describedby="unsaved-changes-description"
      >
        <h3 id="unsaved-changes-heading">存在未保存的修改</h3>
        <p id="unsaved-changes-description">{description}</p>
        <div className="actions">
          <button
            ref={cancelRef}
            type="button"
            className="button button-secondary"
            onClick={onCancel}
          >
            取消
          </button>
          <button type="button" className="button" onClick={onConfirm}>
            确认离开
          </button>
        </div>
      </section>
    </div>
  );
}
