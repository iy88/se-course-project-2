import { useEffect, useRef, useState } from "react";

export function useFullscreen(onEscape: () => void) {
  const workspace = useRef<HTMLDivElement>(null);
  const [fullscreen, setFullscreen] = useState(false);
  const [fallback, setFallback] = useState(false);

  useEffect(() => {
    const update = () => setFullscreen(document.fullscreenElement === workspace.current);
    const dismiss = (event: KeyboardEvent) => {
      if (event.key !== "Escape") return;
      onEscape();
      setFallback(false);
    };
    document.addEventListener("fullscreenchange", update);
    document.addEventListener("keydown", dismiss);
    return () => {
      document.removeEventListener("fullscreenchange", update);
      document.removeEventListener("keydown", dismiss);
    };
  }, [onEscape]);

  async function toggle() {
    if (fallback) {
      setFallback(false);
    } else if (fullscreen) {
      await document.exitFullscreen();
    } else {
      try {
        if (!workspace.current?.requestFullscreen) throw new Error("Fullscreen unavailable");
        await workspace.current.requestFullscreen();
      } catch {
        setFallback(true);
      }
    }
  }

  return { workspace, active: fullscreen || fallback, fallback, toggle };
}
