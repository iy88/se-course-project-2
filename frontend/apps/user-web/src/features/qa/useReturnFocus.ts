import { useEffect, useRef } from "react";

/** Restores focus to the control that opened a drawer, dialog or panel. */
export function useReturnFocus(open: boolean) {
  const openerRef = useRef<HTMLElement | null>(null);
  useEffect(() => {
    if (!open) return;
    const active = document.activeElement;
    openerRef.current = active instanceof HTMLElement && active !== document.body ? active : null;
    return () => {
      const opener = openerRef.current;
      openerRef.current = null;
      if (!opener || !opener.isConnected) return;
      requestAnimationFrame(() => opener.focus({ preventScroll: true }));
    };
  }, [open]);
}
