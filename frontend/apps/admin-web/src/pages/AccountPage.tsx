import { AccountQuotaPanel } from "@project2/account-ui/quota";
import { useContext } from "react";
import { useQueryClient } from "@tanstack/react-query";
import { useNavigate } from "@tanstack/react-router";
import { AccountSettings } from "@project2/account-ui";
import { api } from "../api";
import {
  clearProtectedCaches,
  entryContextQuery,
  identityQuery,
  publishIdentityEvent,
  protectedQueryKey,
} from "../identity";
import { SessionContext, sessionIdentity } from "../session";

export function AccountPage() {
  const current = sessionIdentity(useContext(SessionContext));
  const client = useQueryClient();
  const navigate = useNavigate();
  if (!current) return null;

  const onIdentityChanged = () => {
    void client.invalidateQueries({ queryKey: identityQuery.queryKey });
  };
  const reauthenticate = async () => {
    await client.cancelQueries({ queryKey: identityQuery.queryKey });
    client.setQueryData(identityQuery.queryKey, null);
    clearProtectedCaches(client);
    client.removeQueries({ queryKey: entryContextQuery.queryKey });
    publishIdentityEvent({ type: "signed-out", issuedAt: current.session.issuedAt });
    await navigate({ to: "/sign-in", search: {}, replace: true });
  };

  return (
    <section className="page account-page account-settings-page">
      <header className="page-head">
        <h1>账号设置</h1>
      </header>
      <div className="page">
        <AccountSettings
          identity={current}
          accountApi={api.account}
          onIdentityChanged={onIdentityChanged}
          onReauthenticate={reauthenticate}
        />
        <AccountQuotaPanel
          identity={current}
          accountApi={api.account}
          queryKey={protectedQueryKey(current.accountId, current.session.issuedAt, "llm-quota")}
        />
      </div>
    </section>
  );
}
