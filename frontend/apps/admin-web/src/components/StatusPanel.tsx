import type { ReactNode } from "react";

export function LoadingScreen({ label }: { label: string }) {
  return (
    <div className="status-panel" role="status" aria-busy="true">
      <p>{label}</p>
    </div>
  );
}

export function Notice({
  tone = "error",
  children,
}: {
  tone?: "error" | "info";
  children: ReactNode;
}) {
  return (
    <p className={`notice notice-${tone}`} role={tone === "error" ? "alert" : "status"}>
      {children}
    </p>
  );
}

export function EmptyState({ children }: { children: ReactNode }) {
  return (
    <div className="status-panel">
      <p>{children}</p>
    </div>
  );
}
