import { useQuery } from "@tanstack/react-query";
import { useState } from "react";
import { api } from "../api";
import type { components } from "@project2/api-client";
import { protectedQueryKey } from "../identity";

type Account = components["schemas"]["AdminAccountView"];
type AvatarAccount = Pick<Account, "accountId" | "displayName" | "hasAvatar"> & {
  revision?: number;
};

function avatarUrl(raw: string): string | undefined {
  try {
    const url = new URL(raw);
    return url.protocol === "https:" && !url.username && !url.password ? url.href : undefined;
  } catch {
    return undefined;
  }
}

function useAvatarUrl(queryKey: readonly unknown[], enabled: boolean, load: () => Promise<string>) {
  return useQuery({
    queryKey,
    queryFn: async () => avatarUrl(await load()),
    enabled,
    staleTime: 0,
    gcTime: 0,
  });
}

function AvatarImage({
  displayName,
  url,
  size,
}: {
  displayName: string;
  url?: string;
  size: "list" | "detail";
}) {
  const [badUrl, setBadUrl] = useState<string>();
  const visibleUrl = url && url !== badUrl ? url : undefined;
  return (
    <span className={`avatar ${size === "list" ? "avatar-sm" : "avatar-lg"}`} aria-hidden="true">
      {visibleUrl ? (
        <img
          src={visibleUrl}
          alt=""
          referrerPolicy="no-referrer"
          onError={() => setBadUrl(visibleUrl)}
        />
      ) : null}
      {[...displayName][0] || "?"}
    </span>
  );
}

export function AccountAvatar({
  account,
  size = "list",
}: {
  account: AvatarAccount;
  size?: "list" | "detail";
}) {
  const avatar = useAvatarUrl(
    protectedQueryKey(account.accountId, "avatar", account.revision ?? 0),
    account.hasAvatar,
    async () => (await api.adminAccounts.avatarUrl(account.accountId)).url,
  );
  return <AvatarImage displayName={account.displayName} url={avatar.data} size={size} />;
}
