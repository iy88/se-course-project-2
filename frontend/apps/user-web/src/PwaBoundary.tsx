import { useEffect, useState, type ReactNode } from "react";
import "./pwa.css";

declare const process: { env: { NODE_ENV: string } };

export function PwaBoundary({ children }: { children: ReactNode }) {
  const [offline, setOffline] = useState(!navigator.onLine);
  useEffect(() => {
    if (process.env.NODE_ENV === "production" && "serviceWorker" in navigator) {
      void navigator.serviceWorker
        .register("/sw.js", { scope: "/", updateViaCache: "none" })
        .catch(() => {
          /* Browser policy may disable service workers. */
        });
    }
    function disconnected() {
      setOffline(true);
    }
    function reconnect() {
      window.location.reload();
    }
    window.addEventListener("offline", disconnected);
    window.addEventListener("online", reconnect);
    return () => {
      window.removeEventListener("offline", disconnected);
      window.removeEventListener("online", reconnect);
    };
  }, []);

  if (offline) {
    return (
      <main className="pwa-offline">
        <h1>当前已离线</h1>
        <p>问答、编辑和上传已暂停。连接恢复后将重新验证登录状态并加载此页。</p>
        <button type="button" onClick={() => window.location.reload()}>
          重新连接
        </button>
      </main>
    );
  }
  return children;
}
