import { useQuery, useQueryClient } from "@tanstack/react-query";
import { ApiError, type components } from "@project2/api-client";
import { useEffect, useState } from "react";
import { api } from "../../api";
import { identityQuery, type Identity } from "../../identity";
import { LoadingScreen, RetryPanel } from "../../components/StatusPanel";
import {
  accountError,
  displayName,
  Field,
  FormFeedback,
  FormProblem,
  submitValues,
  useAction,
  value,
} from "./form";

type Profile = components["schemas"]["AccountProfile"];
type MediaType = components["schemas"]["AvatarUploadRequest"]["mediaType"];
const acceptedTypes: readonly string[] = ["image/png", "image/jpeg", "image/webp"];
const profileKey = (id: string) => ["protected", id, "profile"] as const;
const avatarPrefix = (id: string) => ["protected", id, "avatar"] as const;

export function useAccountProfile(accountId: string) {
  return useQuery({ queryKey: profileKey(accountId), queryFn: () => api.account.profile() });
}

function avatarUrl(raw: string) {
  const url = new URL(raw);
  if (url.protocol !== "https:" || url.username || url.password)
    throw new FormProblem("头像地址暂不可用。");
  return url;
}

export function ProfileAvatar({
  profile,
  identity,
  large = false,
}: {
  profile?: Profile;
  identity: Identity;
  large?: boolean;
}) {
  const avatar = useQuery({
    queryKey: [...avatarPrefix(identity.accountId), profile?.revision],
    queryFn: async () => {
      const result = await api.account.avatarUrl();
      return avatarUrl(result.url).href;
    },
    enabled: profile?.hasAvatar === true,
    staleTime: 0,
    gcTime: 0,
  });
  const [badUrl, setBadUrl] = useState("");
  const url = profile?.hasAvatar && avatar.data !== badUrl ? avatar.data : undefined;
  return (
    <span className={large ? "avatar avatar-lg" : "avatar"} aria-hidden="true">
      {url ? (
        <img src={url} alt="" referrerPolicy="no-referrer" onError={() => setBadUrl(url)} />
      ) : (
        [...(profile?.displayName ?? identity.displayName)][0]
      )}
    </span>
  );
}

async function checksum(file: File) {
  const result = await crypto.subtle.digest("SHA-256", await file.arrayBuffer());
  return Array.from(new Uint8Array(result), (part) => part.toString(16).padStart(2, "0")).join("");
}

async function uploadAvatar(file: File, revision: number, onStage: (text: string) => void) {
  if (!acceptedTypes.includes(file.type) || file.size < 1 || file.size > 5 * 1024 * 1024) {
    throw new FormProblem("请选择不超过 5 MB 的 JPG、PNG 或 WebP 图片。");
  }
  const ticket = await api.account.beginAvatarUpload({
    requestId: crypto.randomUUID(),
    sizeBytes: file.size,
    mediaType: file.type as MediaType,
    checksumAlgorithm: "SHA-256",
    checksum: await checksum(file),
  });
  const putUrl = avatarUrl(ticket.putUrl);
  onStage("正在上传头像…");
  // A PUT with a lost response may already have succeeded; confirmation is authoritative.
  let response: Response | undefined;
  try {
    response = await fetch(putUrl, {
      method: "PUT",
      body: file,
      headers: ticket.requiredHeaders,
      credentials: "omit",
      redirect: "error",
      referrerPolicy: "no-referrer",
      signal: AbortSignal.timeout(45_000),
    });
  } catch {
    // Check the signed ticket rather than immediately repeat the upload.
  }
  if (response && !response.ok && response.status < 500 && ![409, 412].includes(response.status)) {
    throw new FormProblem("头像上传未完成，请重新选择图片。");
  }
  onStage("正在确认头像…");
  const receipt = await api.account.confirmAvatarUpload(ticket.uploadId);
  return api.account.setAvatar({
    uploadReceiptId: receipt.uploadReceiptId,
    expectedRevision: revision,
  });
}

export function ProfileSettings({ identity }: { identity: Identity }) {
  const query = useAccountProfile(identity.accountId);
  return (
    <section className="panel account-panel" aria-labelledby="profile-title">
      <h2 id="profile-title">账号资料</h2>
      <div className="profile">
        <ProfileAvatar profile={query.data} identity={identity} large />
        <div className="profile-text">
          <p className="profile-name">{query.data?.displayName ?? identity.displayName}</p>
          <p className="muted">{query.data?.email ?? identity.email}</p>
        </div>
      </div>
      {query.isPending ? <LoadingScreen label="正在加载账号资料…" /> : null}
      {query.isError ? (
        <RetryPanel
          title="资料暂不可用"
          message={accountError(query.error)}
          onRetry={() => void query.refetch()}
          busy={query.isFetching}
        />
      ) : null}
      {query.data && !query.isError ? <ProfileActions profile={query.data} /> : null}
    </section>
  );
}

function useProfileUpdates(accountId: string) {
  const client = useQueryClient();
  const save = (updated: Profile) => {
    client.setQueryData(profileKey(accountId), updated);
    void client.invalidateQueries({ queryKey: avatarPrefix(accountId) });
    void client.invalidateQueries({ queryKey: identityQuery.queryKey });
  };
  const refreshAfterConflict = (error: unknown) => {
    if (error instanceof ApiError && [409, 412].includes(error.status ?? 0)) {
      void client.invalidateQueries({ queryKey: profileKey(accountId) });
    }
  };
  return { client, save, refreshAfterConflict };
}

function ProfileActions({ profile }: { profile: Profile }) {
  const [name, setName] = useState(profile.displayName);
  const [file, setFile] = useState<File>();
  const [stage, setStage] = useState("");
  const action = useAction();
  const { client, save, refreshAfterConflict } = useProfileUpdates(profile.accountId);
  useEffect(() => setName(profile.displayName), [profile.displayName]);
  return (
    <>
      <form
        className="form"
        onSubmit={(event) => {
          const { values } = submitValues(event);
          void action.run(async () => {
            const updated = await api.account.updateProfile({
              displayName: displayName(value(values, "displayName")),
              expectedRevision: profile.revision,
            });
            save(updated);
            return "昵称已更新。";
          }, refreshAfterConflict);
        }}
      >
        <Field
          label="昵称"
          name="displayName"
          value={name}
          onChange={(event) => setName(event.target.value)}
          disabled={action.busy}
          required
        />
        <button
          className="button account-inline-button"
          disabled={action.busy || name.trim() === profile.displayName}
        >
          保存昵称
        </button>
      </form>
      <form
        className="form"
        onSubmit={(event) => {
          const { form } = submitValues(event);
          if (!file) return;
          void action.run(async () => {
            try {
              setStage("正在准备图片…");
              save(await uploadAvatar(file, profile.revision, setStage));
              form.reset();
              setFile(undefined);
              return "头像已更新。";
            } finally {
              setStage("");
            }
          }, refreshAfterConflict);
        }}
      >
        <div className="account-inline-actions">
          <label className="button button-secondary account-file-picker">
            选择图片
            <input
              aria-label="头像图片"
              name="avatar"
              type="file"
              accept={acceptedTypes.join(",")}
              onChange={(event) => setFile(event.target.files?.[0])}
              disabled={action.busy}
            />
          </label>
          <span className="muted account-file-name">{file?.name ?? "未选择图片"}</span>
        </div>
        <small className="muted">JPG、PNG 或 WebP，最大 5 MB。</small>
        <div className="account-inline-actions">
          <button className="button account-inline-button" disabled={action.busy || !file}>
            上传头像
          </button>
          {profile.hasAvatar ? (
            <button
              type="button"
              className="button button-secondary"
              disabled={action.busy}
              onClick={() => {
                void action.run(async () => {
                  await api.account.deleteAvatar(profile.revision);
                  await client.invalidateQueries({ queryKey: profileKey(profile.accountId) });
                  client.removeQueries({ queryKey: avatarPrefix(profile.accountId) });
                  return "已恢复默认头像。";
                }, refreshAfterConflict);
              }}
            >
              恢复默认头像
            </button>
          ) : null}
        </div>
      </form>
      {stage ? <p role="status">{stage}</p> : null}
      <FormFeedback error={action.error} success={action.success} />
    </>
  );
}
