import { ApiError, type components } from "@project2/api-client";
import { useState, type FormEvent } from "react";
import type { AccountApi } from "./types";
import {
  asLimit,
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

type Receipt = { email: string; verificationId: string };

type PasswordRecoveryProps = {
  api: Pick<AccountApi, "requestPasswordResetCode" | "resetPassword">;
  entry: components["schemas"]["EntryContext"];
  onComplete: () => Promise<string | void>;
  sentMessage: string;
  submitClassName: string;
  busyLabel: string;
};

export function PasswordRecoveryForm(props: PasswordRecoveryProps) {
  const { api, entry, onComplete, sentMessage, submitClassName, busyLabel } = props;
  const action = useAction();
  const cooldown = useCooldown();
  const keys = useRequestKeys();
  const [email, setEmail] = useState("");
  const [receipt, setReceipt] = useState<Receipt>();

  function sendCode() {
    void action.run(async () => {
      const address = emailAddress(email);
      const attempt = `request:${address}`;
      const result = await api
        .requestPasswordResetCode(
          { email: address, purpose: "PASSWORD_RESET" },
          entry.csrfToken,
          await keys.forAttempt(attempt),
        )
        .catch((error: unknown) => {
          if (error instanceof ApiError) {
            if (error.retryAfterSeconds) cooldown.start(error.retryAfterSeconds);
            if (error.code === "EMAIL_VERIFICATION_RATE_LIMITED") {
              throw new FormProblem("暂时无法重发。若已获取验证码，请查收已发送的邮件并继续填写。");
            }
          }
          throw error;
        });
      await keys.clear(attempt);
      const first = result.requests[0];
      if (!first) throw new FormProblem("暂时无法完成验证，请重新发送。");
      setReceipt({ email: address, verificationId: first.verificationId });
      cooldown.start(result.resendAfterSeconds);
      return sentMessage;
    });
  }

  function submit(event: FormEvent<HTMLFormElement>) {
    const { values } = submitValues(event);
    void action.run(async () => {
      const address = emailAddress(email);
      const password = readPassword(
        values,
        asLimit(entry.limits.passwordMinLength),
        asLimit(entry.limits.passwordMaxLength),
      );
      const reference =
        receipt?.email === address
          ? { verificationId: receipt.verificationId }
          : { email: address };
      const body = { ...reference, code: value(values, "code"), newPassword: password };
      const attempt = `reset:${JSON.stringify(body)}`;
      await api.resetPassword(body, entry.csrfToken, await keys.forAttempt(attempt));
      await keys.clear(attempt);
      return onComplete();
    });
  }

  const sendLabel =
    cooldown.seconds > 0 ? `${cooldown.seconds} 秒后重发` : receipt ? "重新发送" : "发送验证码";

  return (
    <form className="form" onSubmit={submit}>
      <fieldset className="account-fields" disabled={action.busy}>
        <Field
          label="邮箱"
          name="email"
          type="email"
          autoComplete="username"
          value={email}
          onChange={(event) => {
            setEmail(event.target.value);
            setReceipt(undefined);
          }}
          required
        />
        <div className="account-code-row">
          <CodeField />
          <button
            type="button"
            className="button button-secondary"
            disabled={cooldown.seconds > 0}
            onClick={sendCode}
          >
            {sendLabel}
          </button>
        </div>
        <NewPasswordFields
          min={asLimit(entry.limits.passwordMinLength)}
          max={asLimit(entry.limits.passwordMaxLength)}
        />
        <button type="submit" className={submitClassName}>
          {action.busy ? busyLabel : "重置密码"}
        </button>
      </fieldset>
    </form>
  );
}
