import type { MaintenanceActionBody, MaintenanceItem } from "./maintenance-types";
import { selectMaintenanceActions } from "./maintenance-action-selection";
import { useMaintenanceActionRunner } from "./maintenance-action-controller";
import {
  AssignActionForm,
  CompleteActionForm,
  ProgressActionForm,
  TransferRequestForm,
  type MaintenanceAccountOption,
  type MaintenanceTargetOptions,
} from "./maintenance-action-forms";
import type { MaintenanceActionRunner } from "./maintenance-action-controller";
import { defaultMaintenanceSuccessMessage } from "./maintenance-labels";
import {
  claimActionBody,
  resolveTransferActionBody,
  returnToPoolActionBody,
} from "./maintenance-action-payload";

export type { MaintenanceAccountOption, MaintenanceTargetOptions };

const buttonClassNames = {
  primary: "button",
  secondary: "button button-secondary",
} as const;

function ActionButton({
  label,
  busyLabel,
  busy,
  disabled,
  variant = "primary",
  onClick,
}: {
  label: string;
  busyLabel: string;
  busy: boolean;
  disabled: boolean;
  variant?: keyof typeof buttonClassNames;
  onClick: () => void;
}) {
  return (
    <button
      type="button"
      className={buttonClassNames[variant]}
      disabled={disabled}
      onClick={onClick}
    >
      {busy ? busyLabel : label}
    </button>
  );
}

function HandlingActions({
  item,
  selection,
  targets,
  runner,
}: {
  item: MaintenanceItem;
  selection: ReturnType<typeof selectMaintenanceActions>;
  targets?: MaintenanceTargetOptions;
  runner: MaintenanceActionRunner;
}) {
  const { showClaim, showReturn, showAssign, showProgress, showComplete } = selection;
  return (
    <div className="maintenance-action-section">
      <h3>处理操作</h3>
      {showClaim || showReturn ? (
        <div className="actions">
          {showClaim ? (
            <ActionButton
              label="接手事项"
              busyLabel="正在接手…"
              busy={runner.busyAction === "CLAIM"}
              disabled={runner.disabled}
              onClick={() => void runner.runAction("CLAIM", claimActionBody(item.revision))}
            />
          ) : null}
          {showReturn ? (
            <ActionButton
              label="退回共享池"
              busyLabel="正在退回…"
              busy={runner.busyAction === "RETURN_TO_POOL"}
              disabled={runner.disabled}
              variant="secondary"
              onClick={() =>
                void runner.runAction("RETURN_TO_POOL", returnToPoolActionBody(item.revision))
              }
            />
          ) : null}
        </div>
      ) : null}
      {showAssign ? <AssignActionForm item={item} targets={targets} runner={runner} /> : null}
      {showProgress ? <ProgressActionForm item={item} runner={runner} /> : null}
      {showComplete ? <CompleteActionForm item={item} runner={runner} /> : null}
    </div>
  );
}

function TransferActions({
  item,
  selection,
  targets,
  runner,
}: {
  item: MaintenanceItem;
  selection: ReturnType<typeof selectMaintenanceActions>;
  targets?: MaintenanceTargetOptions;
  runner: MaintenanceActionRunner;
}) {
  const { staleInvitation, showAccept, showReject, showWithdraw, showRequest, currentTransferId } =
    selection;

  function resolveTransfer(action: "ACCEPT_TRANSFER" | "REJECT_TRANSFER" | "WITHDRAW_TRANSFER") {
    if (!currentTransferId) return;
    void runner.runAction(
      action,
      resolveTransferActionBody(action, item.revision, currentTransferId),
    );
  }

  return (
    <div className="maintenance-action-section">
      <h3>移交流程</h3>
      {staleInvitation ? (
        <p className="notice notice-error" role="alert">
          原邀请已失效，不能接受或拒绝该移交请求。
        </p>
      ) : null}
      {showAccept || showReject || showWithdraw ? (
        <div className="actions">
          {showAccept ? (
            <ActionButton
              label="接受移交"
              busyLabel="正在接受…"
              busy={runner.busyAction === "ACCEPT_TRANSFER"}
              disabled={runner.disabled}
              onClick={() => resolveTransfer("ACCEPT_TRANSFER")}
            />
          ) : null}
          {showReject ? (
            <ActionButton
              label="拒绝移交"
              busyLabel="正在拒绝…"
              busy={runner.busyAction === "REJECT_TRANSFER"}
              disabled={runner.disabled}
              variant="secondary"
              onClick={() => resolveTransfer("REJECT_TRANSFER")}
            />
          ) : null}
          {showWithdraw ? (
            <ActionButton
              label="撤回移交"
              busyLabel="正在撤回…"
              busy={runner.busyAction === "WITHDRAW_TRANSFER"}
              disabled={runner.disabled}
              variant="secondary"
              onClick={() => resolveTransfer("WITHDRAW_TRANSFER")}
            />
          ) : null}
        </div>
      ) : null}
      {showRequest ? <TransferRequestForm item={item} targets={targets} runner={runner} /> : null}
    </div>
  );
}

export function MaintenanceActionControls({
  item,
  transferScoped = false,
  originalTransferId,
  targets,
  onAction,
  describeError,
  successMessage = (action) => defaultMaintenanceSuccessMessage(action),
}: {
  item: MaintenanceItem;
  transferScoped?: boolean;
  originalTransferId?: string;
  targets?: MaintenanceTargetOptions;
  onAction: (body: MaintenanceActionBody, idempotencyKey: string) => Promise<void>;
  describeError: (error: unknown) => string;
  successMessage?: (action: MaintenanceActionBody["action"]) => string;
}) {
  const selection = selectMaintenanceActions(item, transferScoped, originalTransferId);
  const runner = useMaintenanceActionRunner({ item, onAction, describeError, successMessage });

  if (!selection.hasAnyAction && !selection.staleInvitation) return null;

  return (
    <section className="maintenance-actions" aria-label="事项操作">
      {runner.error ? (
        <p className="notice notice-error" role="alert">
          {runner.error}
        </p>
      ) : null}
      {runner.status ? (
        <p className="notice" role="status">
          {runner.status}
        </p>
      ) : null}
      {selection.hasHandlingActions ? (
        <HandlingActions item={item} selection={selection} targets={targets} runner={runner} />
      ) : null}
      {selection.hasTransferActions ? (
        <TransferActions item={item} selection={selection} targets={targets} runner={runner} />
      ) : null}
    </section>
  );
}
