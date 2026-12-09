import { Qualifications } from "../features/account/qualification";
import { sessionIdentity, useSessionState } from "../session";

export function QualificationPage() {
  const identity = sessionIdentity(useSessionState());
  if (!identity) return null;
  return (
    <section className="page account-page">
      <header className="page-head">
        <h1>教师资格</h1>
      </header>
      <Qualifications identity={identity} />
    </section>
  );
}
