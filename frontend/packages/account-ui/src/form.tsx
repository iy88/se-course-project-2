import { ApiError } from "@project2/api-client";
import {
  useEffect,
  useId,
  useRef,
  useState,
  type FormEvent,
  type InputHTMLAttributes,
} from "react";
import { toast } from "@project2/ui/notifications";

export function Field({
  label,
  ...props
}: InputHTMLAttributes<HTMLInputElement> & { label: string }) {
  const id = useId();
  return (
    <div className="field">
      <label htmlFor={id}>{label}</label>
      <input id={id} {...props} />
    </div>
  );
}

export function CodeField({ label = "验证码", name = "code" }: { label?: string; name?: string }) {
  return (
    <Field
      label={label}
      name={name}
      inputMode="numeric"
      autoComplete="one-time-code"
      pattern="[0-9]{6}"
      maxLength={6}
      required
    />
  );
}

export function RegistrationPasswordFields({
  min = 12,
  max = 256,
}: {
  min?: number;
  max?: number;
}) {
  const hint = useId();
  return (
    <>
      <Field
        label="密码"
        name="password"
        type="password"
        autoComplete="new-password"
        aria-describedby={hint}
        required
      />
      <Field
        label="确认密码"
        name="confirmation"
        type="password"
        autoComplete="new-password"
        required
      />
      <small id={hint} className="muted">
        使用 {min}–{max} 个字符。
      </small>
    </>
  );
}

export function NewPasswordFields({
  min = 12,
  max = 256,
  hintSuffix,
}: {
  min?: number;
  max?: number;
  hintSuffix?: string;
}) {
  const hint = useId();
  return (
    <>
      <Field
        label="新密码"
        name="password"
        type="password"
        autoComplete="new-password"
        aria-label="新密码"
        aria-describedby={hint}
        required
      />
      <Field
        label="确认密码"
        name="confirmation"
        type="password"
        autoComplete="new-password"
        required
      />
      <small id={hint} className="muted">
        使用 {min}–{max} 个字符{hintSuffix}。
      </small>
    </>
  );
}

export function value(data: FormData, name: string) {
  return String(data.get(name) ?? "");
}

export function asLimit(input: unknown) {
  return typeof input === "number" && Number.isSafeInteger(input) && input > 0 ? input : undefined;
}

export function readPassword(data: FormData, min = 12, max = 256) {
  const password = value(data, "password");
  const length = [...password].length;
  if (length < min || length > max) throw new FormProblem(`密码须为 ${min}–${max} 个字符。`);
  if (password !== value(data, "confirmation")) throw new FormProblem("两次输入的密码不一致。");
  return password;
}

export function emailAddress(raw: string) {
  const email = raw.trim();
  if (email.length > 254 || !/^[^\s@]+@[^\s@]+\.[^\s@]+$/u.test(email)) {
    throw new FormProblem("请输入有效的邮箱地址。");
  }
  return email;
}

export function displayName(raw: string, max = 64) {
  const name = raw.trim();
  if (name.length === 0 || [...name].length > max) {
    throw new FormProblem(`昵称须为 1–${max} 个字符。`);
  }
  return name;
}

export class FormProblem extends Error {}

const accountCodeMessages: Record<string, string> = {
  TEACHER_APPLICATION_PENDING: "已有教师资格申请正在审核，请勿重复提交。",
  AVATAR_UPLOAD_EXPIRED: "头像上传已过期，请重新上传。",
  REVISION_CONFLICT: "账号资料已更新，请刷新后重试。",
  EMAIL_IN_USE: "该邮箱已注册，请使用其他邮箱。",
  EMAIL_NOT_REGISTERED: "该邮箱尚未注册，请核对邮箱地址。",
  INVITATION_CONFLICT: "该邮箱已有有效邀请，请使用邀请邮件中的链接。",
  EMAIL_VERIFICATION_INVALID: "验证码不正确、已过期或已使用。请核对验证码，或重新发送。",
  CURRENT_PASSWORD_INVALID: "当前密码不正确。",
  CSRF_INVALID: "本次验证已失效，请刷新页面后重试。",
};

function rateLimitMessage(seconds?: number) {
  return seconds ? `操作频繁，请在 ${seconds} 秒后重试。` : "操作频繁，请稍后重试。";
}

function statusFallback(error: ApiError) {
  if (error.status === 503 || error.status === undefined) return "服务暂不可用，请稍后重试。";
  if (error.status === 409 || error.status === 412) {
    return error.message || "账号信息已更新，请重新加载后重试。";
  }
  return error.message || "操作未完成，请核对后重试。";
}

export function accountError(error: unknown) {
  if (error instanceof FormProblem) return error.message;
  if (!(error instanceof ApiError)) return "暂时无法完成，请重试。";
  if (error.status === 429) return rateLimitMessage(error.retryAfterSeconds);
  return accountCodeMessages[error.code] ?? statusFallback(error);
}

export function useAction() {
  const inProgress = useRef(false);
  const [busy, setBusy] = useState(false);
  const notification = useRef<string | number>(undefined);

  async function run(operation: () => Promise<string | void>, failed?: (error: unknown) => void) {
    if (inProgress.current) return;
    inProgress.current = true;
    setBusy(true);
    if (notification.current !== undefined) toast.dismiss(notification.current);
    try {
      const message = await operation();
      if (message) notification.current = toast.info(message);
    } catch (cause) {
      failed?.(cause);
      notification.current = toast.error(accountError(cause));
    } finally {
      inProgress.current = false;
      setBusy(false);
    }
  }

  return { busy, run };
}

export function submitValues(event: FormEvent<HTMLFormElement>) {
  event.preventDefault();
  return { values: new FormData(event.currentTarget), form: event.currentTarget };
}

export function useCooldown() {
  const [seconds, setSeconds] = useState(0);
  const deadline = useRef(0);
  useEffect(() => {
    if (seconds <= 0) return;
    const timeout = window.setTimeout(
      () => setSeconds(Math.max(0, Math.ceil((deadline.current - Date.now()) / 1000))),
      1000,
    );
    return () => window.clearTimeout(timeout);
  }, [seconds]);
  return {
    seconds,
    start(duration: number) {
      deadline.current = Date.now() + duration * 1000;
      setSeconds(duration);
    },
  };
}

export function useRequestKeys() {
  const keys = useRef(new Map<string, string>());
  return {
    async forAttempt(payload: string) {
      const attempt = await requestFingerprint(payload);
      const existing = keys.current.get(attempt);
      if (existing) return existing;
      const fresh = crypto.randomUUID();
      keys.current.set(attempt, fresh);
      return fresh;
    },
    async clear(payload: string) {
      keys.current.delete(await requestFingerprint(payload));
    },
  };
}

async function requestFingerprint(payload: string) {
  const digest = await crypto.subtle.digest("SHA-256", new TextEncoder().encode(payload));
  return Array.from(new Uint8Array(digest), (byte) => byte.toString(16).padStart(2, "0")).join("");
}
