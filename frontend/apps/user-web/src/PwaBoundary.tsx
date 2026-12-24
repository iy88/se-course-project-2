import { useEffect, useState, useSyncExternalStore, type ReactNode } from "react";
import { observeWrites, writesPending } from "@project2/api-client/write-activity";
import "./pwa.css";

type InstallPrompt = Event & { prompt: () => Promise<unknown> };
declare const process: { env: { NODE_ENV: string } };

function watchUpdates(onWaiting: (worker: ServiceWorker) => void) {
  let disposed = false;
  function check(worker: ServiceWorker | null) {
    if (!worker || disposed) return;
    const notify = () => {
      if (!disposed && worker.state === "installed" && navigator.serviceWorker.controller) {
        onWaiting(worker);
      }
    };
    notify();
    worker.addEventListener("statechange", notify);
  }
  void navigator.serviceWorker
    .register("/sw.js", { scope: "/", updateViaCache: "none" })
    .then((registration) => {
      check(registration.waiting);
      check(registration.installing);
      registration.addEventListener("updatefound", () => check(registration.installing));
    })
    .catch(() => {
      // Registration can be disabled by the user's browser policy.
    });
  return () => {
    disposed = true;
  };
}

function AppControls() {
  const [prompt, setPrompt] = useState<InstallPrompt>();
  const [update, setUpdate] = useState<ServiceWorker>();
  const busy = useSyncExternalStore(observeWrites, writesPending);

  useEffect(() => {
    function available(event: Event) {
      event.preventDefault();
      setPrompt(event as InstallPrompt);
    }
    function clear() {
      setPrompt(undefined);
    }
    window.addEventListener("beforeinstallprompt", available);
    window.addEventListener("appinstalled", clear);
    const dispose = "serviceWorker" in navigator ? watchUpdates(setUpdate) : undefined;
    return () => {
      window.removeEventListener("beforeinstallprompt", available);
      window.removeEventListener("appinstalled", clear);
      dispose?.();
    };
  }, []);

  function activate() {
    if (!update || writesPending()) return;
    navigator.serviceWorker.addEventListener("controllerchange", () => window.location.reload(), {
      once: true,
    });
    update.postMessage("activate-update");
  }

  if (!prompt && !update) return null;
  return (
    <aside className="pwa-controls" aria-label="应用选项">
      {update ? (
        <button type="button" onClick={activate} disabled={busy}>
          {busy ? "提交或上传完成后可更新" : "更新并刷新"}
        </button>
      ) : (
        <button
          type="button"
          onClick={() => {
            void prompt?.prompt();
            setPrompt(undefined);
          }}
        >
          安装课笺
        </button>
      )}
      <button
        type="button"
        onClick={() => {
          setUpdate(undefined);
          setPrompt(undefined);
        }}
      >
        稍后
      </button>
    </aside>
  );
}

export function PwaBoundary({ children }: { children: ReactNode }) {
  const [offline, setOffline] = useState(!navigator.onLine);
  useEffect(() => {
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
  return (
    <>
      {children}
      {process.env.NODE_ENV === "production" && <AppControls />}
    </>
  );
}
