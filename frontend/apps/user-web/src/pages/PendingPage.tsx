import { AccountPage } from "./AccountPage";
import { QualificationPage } from "./QualificationPage";
import { sessionIdentity, useSessionState } from "../session";

export function PendingPage() {
  const identity = sessionIdentity(useSessionState());
  return identity?.accessLevel === "PENDING_TEACHER" ? <AccountPage /> : <QualificationPage />;
}
