import {
  createContext,
  useCallback,
  useContext,
  useMemo,
  useRef,
  useState,
  type ReactNode,
} from "react";

export type NoticeTone = "info" | "error";

type Notification = { id: number; tone: NoticeTone; message: string };

type Notify = (tone: NoticeTone, message: string) => void;

const NotificationContext = createContext<Notify>(() => undefined);

/**
 * Submit outcomes and rate-limit prompts appear as a closable floating notice, so the form that
 * produced them keeps its position and its values. Field-level validation stays inline.
 */
export function NotificationProvider({ children }: { children: ReactNode }) {
  const [notices, setNotices] = useState<Notification[]>([]);
  const nextId = useRef(1);

  const notify = useCallback<Notify>((tone, message) => {
    const id = nextId.current;
    nextId.current += 1;
    setNotices((current) => [...current, { id, tone, message }]);
  }, []);

  const dismiss = useCallback((id: number) => {
    setNotices((current) => current.filter((notice) => notice.id !== id));
  }, []);

  const value = useMemo(() => notify, [notify]);

  return (
    <NotificationContext.Provider value={value}>
      {children}
      <div className="notification-layer" aria-live="polite">
        {notices.map((notice) => (
          <div
            key={notice.id}
            className={`notification notification-${notice.tone}`}
            role={notice.tone === "error" ? "alert" : "status"}
          >
            <span className="notification-text">{notice.message}</span>
            <button
              type="button"
              className="notification-close"
              aria-label="关闭提示"
              onClick={() => dismiss(notice.id)}
            >
              ×
            </button>
          </div>
        ))}
      </div>
    </NotificationContext.Provider>
  );
}

export function useNotify(): Notify {
  return useContext(NotificationContext);
}
