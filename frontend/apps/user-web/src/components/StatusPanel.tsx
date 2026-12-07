type LoadingProps = { label: string };

export function LoadingScreen({ label }: LoadingProps) {
  return (
    <div className="status-card loading-card" role="status">
      <span className="spinner" aria-hidden="true" />
      <p>{label}</p>
    </div>
  );
}

type RetryPanelProps = {
  title: string;
  message: string;
  actionLabel?: string;
  onRetry: () => void;
  busy?: boolean;
};

export function RetryPanel({
  title,
  message,
  actionLabel = "重试",
  onRetry,
  busy = false,
}: RetryPanelProps) {
  return (
    <section className="status-card" role="alert">
      <h2>{title}</h2>
      <p>{message}</p>
      <button type="button" className="button" onClick={onRetry} disabled={busy}>
        {busy ? "正在重试…" : actionLabel}
      </button>
    </section>
  );
}

type NoticeProps = {
  tone: "error" | "info";
  children: React.ReactNode;
};

export function Notice({ tone, children }: NoticeProps) {
  return (
    <p
      className={tone === "error" ? "notice notice-error" : "notice"}
      role={tone === "error" ? "alert" : "status"}
    >
      {children}
    </p>
  );
}
