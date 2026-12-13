type Session = {
  key: string;
  controller: AbortController;
  releaseTimer?: ReturnType<typeof setTimeout>;
};

const RELEASE_GRACE_MS = 250;

let session: Session | null = null;

/**
 * Starts one prefetch pass per reading position. React StrictMode reruns an effect with the same
 * position, so an identical key resumes the running pass instead of requesting it twice; a new
 * position aborts the old pass before the next one starts.
 */
export function startPrefetchSession(
  key: string,
  run: (signal: AbortSignal) => Promise<unknown>,
): void {
  if (session?.key === key) {
    if (session.releaseTimer !== undefined) clearTimeout(session.releaseTimer);
    session.releaseTimer = undefined;
    return;
  }
  session?.controller.abort();
  const controller = new AbortController();
  session = { key, controller };
  void run(controller.signal).catch(() => undefined);
}

/** A real unmount cancels the pass after a grace period that absorbs the StrictMode cleanup. */
export function releasePrefetchSession(): void {
  const current = session;
  if (!current || current.releaseTimer !== undefined) return;
  current.releaseTimer = setTimeout(() => {
    if (session !== current) return;
    current.controller.abort();
    session = null;
  }, RELEASE_GRACE_MS);
}
