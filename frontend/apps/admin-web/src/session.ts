import { createContext, useContext } from "react";
import type { Identity } from "./identity";

/**
 * What this tab currently knows about the session. `checking` and `unavailable` both mean the
 * identity is unknown, so management content must stay hidden until a check succeeds.
 */
export type SessionState =
  | { status: "ready"; identity: Identity | null }
  | { status: "checking" }
  | { status: "unavailable"; error: unknown };

export const SessionContext = createContext<SessionState>({ status: "ready", identity: null });

export function useSessionState(): SessionState {
  return useContext(SessionContext);
}

/** The signed-in identity, or null while it is anonymous or not yet verified. */
export function sessionIdentity(session: SessionState): Identity | null {
  return session.status === "ready" ? session.identity : null;
}
