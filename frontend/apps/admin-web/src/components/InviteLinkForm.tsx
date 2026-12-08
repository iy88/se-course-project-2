import { ApiError } from "@project2/api-client";
import { toast } from "@project2/ui/notifications";
import { useEffect, useState, type FormEvent } from "react";
import { api } from "../api";
import { apiErrorMessage } from "../messages";

function secondsUntil(nextRequestAt: number): number {
  return Math.max(0, Math.ceil((nextRequestAt - Date.now()) / 1000));
}

function useRemainingSeconds(nextRequestAt: number): number {
  const [seconds, setSeconds] = useState(() => secondsUntil(nextRequestAt));

  useEffect(() => {
    const tick = () => setSeconds(secondsUntil(nextRequestAt));
    tick();
    if (nextRequestAt <= Date.now()) return;
    const timer = window.setInterval(tick, 250);
    return () => window.clearInterval(timer);
  }, [nextRequestAt]);

  return seconds;
}

export function InviteLinkForm({
  entryCsrfToken,
  refreshEntry,
  refreshStatus,
  token,
  nextRequestAt,
  setNextRequestAt,
}: {
  entryCsrfToken: string;
  refreshEntry: () => void;
  refreshStatus?: () => Promise<unknown>;
  token: string;
  nextRequestAt: number;
  setNextRequestAt: (timestamp: number) => void;
}) {
  const [pending, setPending] = useState(false);
  const [problem, setProblem] = useState<string>();
  const seconds = useRemainingSeconds(nextRequestAt);

  useEffect(() => {
    setProblem(undefined);
  }, [token]);

  async function requestLink(event: FormEvent<HTMLFormElement>) {
    event.preventDefault();
    if (pending || secondsUntil(nextRequestAt)) return;
    const email = String(new FormData(event.currentTarget).get("email") ?? "").trim();
    const startCooldown = (delay: number) => setNextRequestAt(Date.now() + delay * 1000);
    setProblem(undefined);
    setPending(true);
    try {
      const result = await api.account.resendInvitation({ token, email }, entryCsrfToken);
      startCooldown(result.resendAfterSeconds);
      toast.info("补发申请已提交。请查收新的管理员激活邮件。");
    } catch (failure) {
      if (failure instanceof ApiError && failure.code === "EMAIL_VERIFICATION_INVALID") {
        const message = "该邮箱与邀请链接不匹配，或邀请已失效。";
        setProblem(message);
        try {
          await refreshStatus?.();
        } catch {
          // Keep the rejection visible even when the status recheck is temporarily unavailable.
        }
        toast.error(message);
        return;
      }
      if (failure instanceof ApiError) {
        if (failure.code === "CSRF_INVALID") refreshEntry();
        if (failure.status === 429 && failure.retryAfterSeconds) {
          startCooldown(failure.retryAfterSeconds);
        }
      }
      toast.error(apiErrorMessage(failure));
    } finally {
      setPending(false);
    }
  }

  return (
    <form className="form" aria-label="重新获取管理员邀请链接" onSubmit={requestLink}>
      <label className="field">
        <span>受邀邮箱</span>
        <input
          name="email"
          type="email"
          autoComplete="email"
          required
          aria-invalid={Boolean(problem)}
          aria-describedby={problem ? "admin-invite-problem" : undefined}
          onChange={() => setProblem(undefined)}
        />
      </label>
      {problem ? (
        <p id="admin-invite-problem" className="notice notice-error" role="alert">
          {problem}
        </p>
      ) : null}
      <button className="button button-primary" type="submit" disabled={pending || seconds > 0}>
        {seconds > 0 ? `${seconds} 秒后重试` : "发送邀请链接"}
      </button>
    </form>
  );
}
