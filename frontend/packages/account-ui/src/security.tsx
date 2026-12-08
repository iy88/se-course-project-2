import { ApiError } from "@project2/api-client";
import { useState } from "react";
import type { AccountApi, Identity } from "./types";
import {
  CodeField,
  emailAddress,
  Field,
  FormProblem,
  NewPasswordFields,
  readPassword,
  submitValues,
  useAction,
  useCooldown,
  useRequestKeys,
  value,
} from "./form";

type VerificationPair = { email: string; oldId: string; newId: string };
export type Reauthenticate = (notice: "password" | "email") => Promise<void>;

export function SecuritySettings({
  identity,
  accountApi,
  reauthenticate,
}: {
  identity: Identity;
  accountApi: AccountApi;
  reauthenticate: Reauthenticate;
}) {
  return (
    <>
      <PasswordSettings accountApi={accountApi} reauthenticate={reauthenticate} />
      <EmailSettings
        email={identity.email}
        accountApi={accountApi}
        reauthenticate={reauthenticate}
      />
    </>
  );
}

function PasswordSettings({
  accountApi,
  reauthenticate,
}: {
  accountApi: AccountApi;
  reauthenticate: Reauthenticate;
}) {
  const action = useAction();
  const [hasAllPasswords, setHasAllPasswords] = useState(false);
  return (
    <section className="panel account-panel" aria-labelledby="password-settings-title">
      <h2 id="password-settings-title">修改密码</h2>
      <form
        className="form"
        onInput={(event) => {
          const values = new FormData(event.currentTarget);
          setHasAllPasswords(
            ["currentPassword", "password", "confirmation"].every(
              (name) => value(values, name) !== "",
            ),
          );
        }}
        onReset={() => setHasAllPasswords(false)}
        onSubmit={(event) => {
          const { values, form } = submitValues(event);
          void action.run(async () => {
            await accountApi.changePassword({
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
          <NewPasswordFields hintSuffix="，保存后需要重新登录" />
          <button className="button account-inline-button" disabled={!hasAllPasswords}>
            保存新密码
          </button>
        </fieldset>
      </form>
    </section>
  );
}

function EmailChangeFields({
  busy,
  newEmail,
  hasNewEmail,
  cooldownSeconds,
  hasBothCodes,
  onNewEmail,
  onSend,
}: {
  busy: boolean;
  newEmail: string;
  hasNewEmail: boolean;
  cooldownSeconds: number;
  hasBothCodes: boolean;
  onNewEmail: (value: string) => void;
  onSend: () => void;
}) {
  return (
    <fieldset className="account-fields" disabled={busy}>
      <Field
        label="新邮箱"
        name="newEmail"
        type="email"
        autoComplete="email"
        value={newEmail}
        onChange={(event) => onNewEmail(event.target.value)}
        required
      />
      <button
        type="button"
        className="button button-secondary account-inline-button"
        disabled={!hasNewEmail || cooldownSeconds > 0}
        onClick={onSend}
      >
        {cooldownSeconds > 0 ? `${cooldownSeconds} 秒后重发` : "向两个邮箱发送验证码"}
      </button>
      <div className="account-code-pair" key={newEmail}>
        <CodeField label="当前邮箱验证码" name="oldCode" />
        <CodeField label="新邮箱验证码" name="newCode" />
      </div>
      <p className="muted account-note">保存后请使用新邮箱重新登录。</p>
      <button className="button account-inline-button" disabled={!hasNewEmail || !hasBothCodes}>
        确认更换邮箱
      </button>
    </fieldset>
  );
}

function EmailSettings({
  email,
  accountApi,
  reauthenticate,
}: {
  email: string;
  accountApi: AccountApi;
  reauthenticate: Reauthenticate;
}) {
  const [newEmail, setNewEmail] = useState("");
  const [hasBothCodes, setHasBothCodes] = useState(false);
  const hasNewEmail = newEmail.trim() !== "";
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
        const confirmation = await accountApi.requestEmailChangeCodes(
          { email: address, purpose: "EMAIL_CHANGE" },
          await keys.forAttempt(attempt),
        );
        await keys.clear(attempt);
        const old = confirmation.requests.find((request) => request.side === "OLD");
        const next = confirmation.requests.find((request) => request.side === "NEW");
        if (!old || !next) throw new FormProblem("暂时无法完成邮箱验证，请重新发送。");
        setPair({ email: address, oldId: old.verificationId, newId: next.verificationId });
        cooldown.start(confirmation.resendAfterSeconds);
        return confirmation.reused
          ? "请查收之前发往当前邮箱与新邮箱的验证码。"
          : "验证码已分别发送至当前邮箱与新邮箱。";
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
        onInput={(event) => {
          const values = new FormData(event.currentTarget);
          setHasBothCodes(["oldCode", "newCode"].every((name) => value(values, name) !== ""));
        }}
        onReset={() => setHasBothCodes(false)}
        onSubmit={(event) => {
          const { values, form } = submitValues(event);
          void action.run(async () => {
            const address = emailAddress(newEmail);
            const references =
              pair?.email === address
                ? { oldVerificationId: pair.oldId, newVerificationId: pair.newId }
                : {};
            const body = {
              newEmail: address,
              ...references,
              oldCode: value(values, "oldCode"),
              newCode: value(values, "newCode"),
            };
            const attempt = `change-email:${JSON.stringify(body)}`;
            await accountApi.changeEmail(body, await keys.forAttempt(attempt));
            await keys.clear(attempt);
            form.reset();
            await reauthenticate("email");
          });
        }}
      >
        <EmailChangeFields
          busy={action.busy}
          newEmail={newEmail}
          hasNewEmail={hasNewEmail}
          cooldownSeconds={cooldown.seconds}
          hasBothCodes={hasBothCodes}
          onNewEmail={(value) => {
            setNewEmail(value);
            setPair(undefined);
            setHasBothCodes(false);
          }}
          onSend={send}
        />
      </form>
    </section>
  );
}
