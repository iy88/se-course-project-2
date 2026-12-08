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
  onBack,
  nextRequestAt,
  setNextRequestAt,
}: {
  entryCsrfToken: string;
  refreshEntry: () => void;
  onBack?: () => void;
  nextRequestAt: number;
  setNextRequestAt: (timestamp: number) => void;
}) {
  const [pending, setPending] = useState(false);
  const seconds = useRemainingSeconds(nextRequestAt);

  async function requestLink(event: FormEvent<HTMLFormElement>) {
    event.preventDefault();
    if (pending || secondsUntil(nextRequestAt)) return;
    const email = String(new FormData(event.currentTarget).get("email") ?? "").trim();
    const startCooldown = (delay: number) => setNextRequestAt(Date.now() + delay * 1000);
    setPending(true);
    try {
      const result = await api.account.requestEntryCode(
        { email, purpose: "INVITE_ADMIN" },
        entryCsrfToken,
      );
      startCooldown(result.resendAfterSeconds);
      toast.info("请求已提交。若该邮箱有有效邀请，请查收新的激活链接。");
    } catch (failure) {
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
        <input name="email" type="email" autoComplete="email" required />
      </label>
      <button className="button button-primary" type="submit" disabled={pending || seconds > 0}>
        {seconds > 0 ? `${seconds} 秒后重试` : "发送邀请链接"}
      </button>
      {onBack ? (
        <button type="button" className="link-button" disabled={pending} onClick={onBack}>
          返回激活
        </button>
      ) : null}
    </form>
  );
}
