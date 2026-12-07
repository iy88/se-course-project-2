import { useQueryClient } from "@tanstack/react-query";
import { useNavigate } from "@tanstack/react-router";
import { ApiError } from "@project2/api-client";
import { useState } from "react";
import { api } from "../../api";
import {
  clearProtectedCaches,
  entryContextQuery,
  identityQueryKey,
  publishIdentityEvent,
  type Identity,
} from "../../identity";
import {
  CodeField,
  emailAddress,
  Field,
  FormFeedback,
  FormProblem,
  PasswordFields,
  readPassword,
  submitValues,
  useAction,
  useCooldown,
  useRequestKeys,
  value,
} from "./form";

type VerificationPair = { email: string; oldId: string; newId: string };
type Reauthenticate = (notice: "password" | "email") => Promise<void>;

export function SecuritySettings({ identity }: { identity: Identity }) {
  const client = useQueryClient();
  const navigate = useNavigate();
  async function reauthenticate(notice: "password" | "email") {
    await client.cancelQueries({ queryKey: identityQueryKey });
    client.setQueryData(identityQueryKey, null);
    clearProtectedCaches(client);
    client.removeQueries({ queryKey: entryContextQuery.queryKey });
    publishIdentityEvent({ type: "signed-out", issuedAt: identity.session.issuedAt });
    await navigate({ to: "/login", search: { notice, redirect: undefined }, replace: true });
  }

  return (
    <>
      <PasswordSettings reauthenticate={reauthenticate} />
      <EmailSettings email={identity.email} reauthenticate={reauthenticate} />
    </>
  );
}

function PasswordSettings({ reauthenticate }: { reauthenticate: Reauthenticate }) {
  const action = useAction();
  return (
    <section className="panel account-panel" aria-labelledby="password-settings-title">
      <h2 id="password-settings-title">修改密码</h2>
      <form
        className="form"
        onSubmit={(event) => {
          const { values, form } = submitValues(event);
          void action.run(async () => {
            await api.account.changePassword({
              currentPassword: value(values, "currentPassword"),
              newPassword: readPassword(values),
            });
            form.reset();
            await reauthenticate("password");
          });
        }}
      >
        <fieldset className="account-fields" disabled={action.busy}>
          <Field
            label="当前密码"
            name="currentPassword"
            type="password"
            autoComplete="current-password"
            required
          />
          <PasswordFields />
          <p className="muted account-note">保存后需要重新登录。</p>
          <FormFeedback error={action.error} success={action.success} />
          <button className="button account-inline-button">保存新密码</button>
        </fieldset>
      </form>
    </section>
  );
}

function EmailSettings({
  email,
  reauthenticate,
}: {
  email: string;
  reauthenticate: Reauthenticate;
}) {
  const [newEmail, setNewEmail] = useState("");
  const [pair, setPair] = useState<VerificationPair>();
  const action = useAction();
  const cooldown = useCooldown();
  const keys = useRequestKeys();

  function send() {
    void action.run(
      async () => {
        const address = emailAddress(newEmail);
        if (address.toLowerCase() === email.toLowerCase())
          throw new FormProblem("请输入与你当前邮箱不同的新地址。");
        const attempt = `email-verification:${address}`;
        const confirmation = await api.account.requestEmailChangeCodes(
          { email: address, purpose: "EMAIL_CHANGE" },
          await keys.forAttempt(attempt),
        );
        await keys.clear(attempt);
        const old = confirmation.requests.find((request) => request.side === "OLD");
        const next = confirmation.requests.find((request) => request.side === "NEW");
        if (!old || !next) throw new FormProblem("暂时无法完成邮箱验证，请重新发送。");
        setPair({ email: address, oldId: old.verificationId, newId: next.verificationId });
        cooldown.start(confirmation.resendAfterSeconds);
        return "验证码已分别发送至当前邮箱与新邮箱。";
      },
      (error) => {
        if (error instanceof ApiError && error.retryAfterSeconds)
          cooldown.start(error.retryAfterSeconds);
      },
    );
  }

  return (
    <section className="panel account-panel" aria-labelledby="email-settings-title">
      <h2 id="email-settings-title">更换邮箱</h2>

      <form
        className="form"
        onSubmit={(event) => {
          const { values, form } = submitValues(event);
          void action.run(async () => {
            if (!pair || pair.email !== emailAddress(newEmail))
              throw new FormProblem("请先获取两封验证码。");
            const body = {
              newEmail: pair.email,
              oldVerificationId: pair.oldId,
              newVerificationId: pair.newId,
              oldCode: value(values, "oldCode"),
              newCode: value(values, "newCode"),
            };
            const attempt = `change-email:${JSON.stringify(body)}`;
            await api.account.changeEmail(body, await keys.forAttempt(attempt));
            await keys.clear(attempt);
            form.reset();
            await reauthenticate("email");
          });
        }}
      >
        <fieldset className="account-fields" disabled={action.busy}>
          <Field
            label="新邮箱"
            name="newEmail"
            type="email"
            autoComplete="email"
            value={newEmail}
            onChange={(event) => {
              setNewEmail(event.target.value);
              setPair(undefined);
            }}
            required
          />
          <button
            type="button"
            className="button button-secondary account-inline-button"
            disabled={cooldown.seconds > 0}
            onClick={send}
          >
            {cooldown.seconds > 0 ? `${cooldown.seconds} 秒后重发` : "向两个邮箱发送验证码"}
          </button>
          {pair ? (
            <>
              <div className="account-code-pair" key={pair.oldId}>
                <CodeField label="当前邮箱验证码" name="oldCode" />
                <CodeField label="新邮箱验证码" name="newCode" />
              </div>
              <p className="muted account-note">保存后请使用新邮箱重新登录。</p>
              <button className="button account-inline-button">确认更换邮箱</button>
            </>
          ) : null}
          <FormFeedback error={action.error} success={action.success} />
        </fieldset>
      </form>
    </section>
  );
}
