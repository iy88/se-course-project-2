import { Link } from "@tanstack/react-router";
import { useEffect, useId, useRef, useState } from "react";
import { canUse, type Identity } from "../identity";
import { ProfileAvatar, useAccountProfile } from "../features/account/profile";
import { accessLevelLabel } from "../messages";

type Props = {
  identity: Identity;
  signingOut: boolean;
  onSignOut: () => void;
};

const chevron = (
  <svg viewBox="0 0 16 16" fill="none" stroke="currentColor" strokeWidth="1.6" aria-hidden="true">
    <path d="m4 6 4 4 4-4" />
  </svg>
);

const closeDelay = 160;

/**
 * Open state and pointer/focus behaviour for the account menu. Hover opens it on desktop, click
 * or tap toggles it elsewhere, and Escape returns focus to the trigger.
 */
function useAccountMenu() {
  const [open, setOpen] = useState(false);
  const menuId = useId();
  const root = useRef<HTMLDivElement>(null);
  const trigger = useRef<HTMLButtonElement>(null);
  const closeTimer = useRef<number | undefined>(undefined);
  const openedByHover = useRef(false);

  function cancelClose() {
    if (closeTimer.current !== undefined) {
      window.clearTimeout(closeTimer.current);
      closeTimer.current = undefined;
    }
  }

  useEffect(
    () => () => {
      if (closeTimer.current !== undefined) {
        window.clearTimeout(closeTimer.current);
      }
    },
    [],
  );

  useEffect(() => {
    if (!open) {
      return;
    }
    function onPointerDown(event: PointerEvent) {
      if (!root.current?.contains(event.target as Node)) {
        openedByHover.current = false;
        setOpen(false);
      }
    }
    document.addEventListener("pointerdown", onPointerDown);
    return () => document.removeEventListener("pointerdown", onPointerDown);
  }, [open]);

  function close() {
    cancelClose();
    openedByHover.current = false;
    setOpen(false);
  }

  function toggle() {
    if (openedByHover.current) {
      // The hover that preceded this click already opened the menu; keep it open.
      openedByHover.current = false;
      return;
    }
    setOpen((current) => !current);
  }

  function handlePointerEnter(event: React.PointerEvent) {
    if (event.pointerType !== "mouse") {
      return;
    }
    cancelClose();
    if (!open) {
      setOpen(true);
      openedByHover.current = true;
    }
  }

  function handlePointerLeave(event: React.PointerEvent) {
    if (event.pointerType !== "mouse") {
      return;
    }
    cancelClose();
    closeTimer.current = window.setTimeout(() => {
      openedByHover.current = false;
      setOpen(false);
    }, closeDelay);
  }

  function handleKeyDown(event: React.KeyboardEvent) {
    if (event.key === "Escape" && open) {
      event.stopPropagation();
      close();
      trigger.current?.focus();
    }
  }

  function handleBlur(event: React.FocusEvent) {
    if (!root.current?.contains(event.relatedTarget as Node)) {
      close();
    }
  }

  return {
    open,
    menuId,
    root,
    trigger,
    close,
    toggle,
    handlePointerEnter,
    handlePointerLeave,
    handleKeyDown,
    handleBlur,
  };
}

function AccountPopover({
  identity,
  menuId,
  signingOut,
  onClose,
  onSignOut,
}: {
  identity: Identity;
  menuId: string;
  signingOut: boolean;
  onClose: () => void;
  onSignOut: () => void;
}) {
  const pending = identity.accessLevel === "PENDING_TEACHER";
  return (
    <div className="account-popover" id={menuId}>
      <div className="account-identity">
        <p className="account-identity-name">{identity.displayName}</p>
        <p className="muted account-identity-email">{identity.email}</p>
        <p className="account-tags">
          <span className="tag">
            {pending ? "教师资格审核中" : accessLevelLabel(identity.accessLevel)}
          </span>
        </p>
      </div>
      <div className="account-links">
        {canUse(identity, "student") ? (
          <Link to="/account" className="account-link" onClick={onClose}>
            账号设置
          </Link>
        ) : null}
        {pending ? (
          <Link to="/pending" className="account-link" onClick={onClose}>
            查看审核状态
          </Link>
        ) : null}
      </div>
      <button
        type="button"
        className="account-signout"
        onClick={() => {
          onClose();
          onSignOut();
        }}
        disabled={signingOut}
      >
        {signingOut ? "正在退出…" : "退出登录"}
      </button>
    </div>
  );
}

export function AccountMenu({ identity, signingOut, onSignOut }: Props) {
  const menu = useAccountMenu();
  const profile = useAccountProfile(identity.accountId);

  return (
    <div
      className="account-menu"
      ref={menu.root}
      onPointerEnter={menu.handlePointerEnter}
      onPointerLeave={menu.handlePointerLeave}
      onKeyDown={menu.handleKeyDown}
      onBlur={menu.handleBlur}
    >
      <button
        ref={menu.trigger}
        type="button"
        className="account-trigger"
        aria-label={`账号菜单：${identity.displayName}`}
        aria-expanded={menu.open}
        aria-controls={menu.open ? menu.menuId : undefined}
        onClick={menu.toggle}
      >
        <ProfileAvatar profile={profile.data} identity={identity} />
        <span className="account-name">{identity.displayName}</span>
        <span className="account-chevron" aria-hidden="true">
          {chevron}
        </span>
      </button>
      {menu.open ? (
        <AccountPopover
          identity={identity}
          menuId={menu.menuId}
          signingOut={signingOut}
          onClose={menu.close}
          onSignOut={onSignOut}
        />
      ) : null}
    </div>
  );
}
