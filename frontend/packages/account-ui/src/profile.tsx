import { useQuery, useQueryClient } from "@tanstack/react-query";
import { ApiError, type components } from "@project2/api-client";
import { putObject } from "@project2/api-client/object-upload";
import { useEffect, useRef, useState } from "react";
import { ImageCropper } from "./image-cropper";
import type { AccountApi, Identity } from "./types";
import {
  accountError,
  displayName,
  Field,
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

export function useAccountProfile(accountId: string, accountApi: AccountApi) {
  return useQuery({ queryKey: profileKey(accountId), queryFn: () => accountApi.profile() });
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
  accountApi,
  large = false,
}: {
  profile?: Profile;
  identity: Identity;
  accountApi: AccountApi;
  large?: boolean;
}) {
  const avatar = useQuery({
    queryKey: [...avatarPrefix(identity.accountId), profile?.revision],
    queryFn: async () => {
      const result = await accountApi.avatarUrl();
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

async function uploadAvatar(
  accountApi: AccountApi,
  file: File,
  revision: number,
  onStage: (text: string) => void,
) {
  if (!acceptedTypes.includes(file.type) || file.size < 1 || file.size > 5 * 1024 * 1024) {
    throw new FormProblem("请选择不超过 5 MB 的 JPG、PNG 或 WebP 图片。");
  }
  const ticket = await accountApi.beginAvatarUpload({
    requestId: crypto.randomUUID(),
    sizeBytes: file.size,
    mediaType: file.type as MediaType,
    checksumAlgorithm: "SHA-256",
    checksum: await checksum(file),
  });
  onStage("正在上传头像…");
  const { status } = await putObject(ticket, file);
  if (status !== undefined && status >= 300 && status < 500 && ![409, 412].includes(status)) {
    throw new FormProblem("头像上传未完成，请重新选择图片。");
  }
  // Confirm the signed ticket even when storage did not return a response.
  onStage("正在确认头像…");
  const receipt = await accountApi.confirmAvatarUpload(ticket.uploadId);
  return accountApi.setAvatar({
    uploadReceiptId: receipt.uploadReceiptId,
    expectedRevision: revision,
  });
}

export function ProfileSettings({
  identity,
  accountApi,
  onIdentityChanged,
}: {
  identity: Identity;
  accountApi: AccountApi;
  onIdentityChanged: () => void;
}) {
  const query = useAccountProfile(identity.accountId, accountApi);
  return (
    <section className="panel account-panel profile-panel" aria-labelledby="profile-title">
      <h2 id="profile-title">账号资料</h2>
      {query.isPending ? (
        <p className="muted" role="status">
          正在加载账号资料…
        </p>
      ) : null}
      {query.isError ? (
        <div className="notice notice-error" role="alert">
          {accountError(query.error)}
          <button type="button" className="link-button" onClick={() => void query.refetch()}>
            重试
          </button>
        </div>
      ) : null}
      {query.data && !query.isError ? (
        <ProfileActions
          profile={query.data}
          identity={identity}
          accountApi={accountApi}
          onIdentityChanged={onIdentityChanged}
        />
      ) : null}
    </section>
  );
}

function useProfileUpdates(accountId: string, onIdentityChanged: () => void) {
  const client = useQueryClient();
  const save = (updated: Profile) => {
    client.setQueryData(profileKey(accountId), updated);
    void client.invalidateQueries({ queryKey: avatarPrefix(accountId) });
    onIdentityChanged();
  };
  const refreshAfterConflict = (error: unknown) => {
    if (error instanceof ApiError && [409, 412].includes(error.status ?? 0)) {
      void client.invalidateQueries({ queryKey: profileKey(accountId) });
    }
  };
  return { client, save, refreshAfterConflict };
}

function useAvatarActions(
  profile: Profile,
  accountApi: AccountApi,
  action: ReturnType<typeof useAction>,
  { client, save, refreshAfterConflict }: ReturnType<typeof useProfileUpdates>,
) {
  const [file, setFile] = useState<File>();
  const [stage, setStage] = useState("");
  function selectAvatar(selected: File) {
    if (
      !acceptedTypes.includes(selected.type) ||
      selected.size < 1 ||
      selected.size > 5 * 1024 * 1024
    ) {
      void action.run(async () => {
        throw new FormProblem("请选择不超过 5 MB 的 JPG、PNG 或 WebP 图片。");
      });
      return;
    }
    setFile(selected);
  }

  function removeAvatar() {
    void action.run(async () => {
      await accountApi.deleteAvatar(profile.revision);
      await client.invalidateQueries({ queryKey: profileKey(profile.accountId) });
      client.removeQueries({ queryKey: avatarPrefix(profile.accountId) });
      return "已恢复默认头像。";
    }, refreshAfterConflict);
  }

  function uploadCropped(cropped: File) {
    setFile(undefined);
    void action.run(async () => {
      try {
        setStage("正在准备图片…");
        save(await uploadAvatar(accountApi, cropped, profile.revision, setStage));
        return "头像已更新。";
      } finally {
        setStage("");
      }
    }, refreshAfterConflict);
  }

  return {
    file,
    stage,
    selectAvatar,
    removeAvatar,
    uploadCropped,
    cancelCrop: () => setFile(undefined),
  };
}

function ProfileActions({
  profile,
  identity,
  accountApi,
  onIdentityChanged,
}: {
  profile: Profile;
  identity: Identity;
  accountApi: AccountApi;
  onIdentityChanged: () => void;
}) {
  const [editing, setEditing] = useState(false);
  const [name, setName] = useState(profile.displayName);
  const action = useAction();
  const updates = useProfileUpdates(profile.accountId, onIdentityChanged);
  useEffect(() => setName(profile.displayName), [profile.displayName]);
  const { save, refreshAfterConflict } = updates;
  const { file, stage, selectAvatar, removeAvatar, uploadCropped, cancelCrop } = useAvatarActions(
    profile,
    accountApi,
    action,
    updates,
  );
  return (
    <>
      <div className="profile-summary">
        <AvatarControls
          profile={profile}
          identity={identity}
          accountApi={accountApi}
          busy={action.busy}
          onSelect={selectAvatar}
          onRemove={removeAvatar}
        />
        <button
          type="button"
          className="button button-secondary button-sm"
          aria-expanded={editing}
          aria-controls="profile-name-form"
          disabled={action.busy}
          onClick={() => {
            setName(profile.displayName);
            setEditing(!editing);
          }}
        >
          {editing ? "取消修改" : "修改昵称"}
        </button>
      </div>
      {file ? <ImageCropper file={file} onConfirm={uploadCropped} onCancel={cancelCrop} /> : null}
      <div id="profile-name-form" hidden={!editing}>
        {editing ? (
          <form
            className="form profile-name-form"
            onSubmit={(event) => {
              const { values } = submitValues(event);
              void action.run(async () => {
                const updated = await accountApi.updateProfile({
                  displayName: displayName(value(values, "displayName")),
                  expectedRevision: profile.revision,
                });
                save(updated);
                setEditing(false);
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
        ) : null}
      </div>
      {stage ? <p role="status">{stage}</p> : null}
    </>
  );
}

function AvatarControls({
  profile,
  identity,
  accountApi,
  busy,
  onSelect,
  onRemove,
}: {
  profile: Profile;
  identity: Identity;
  accountApi: AccountApi;
  busy: boolean;
  onSelect: (file: File) => void;
  onRemove: () => void;
}) {
  const picker = useRef<HTMLInputElement>(null);
  return (
    <div className="profile">
      <div className="profile-avatar-controls">
        <button
          type="button"
          className="profile-avatar-picker"
          onClick={() => picker.current?.click()}
          disabled={busy}
          aria-label="更换头像"
        >
          <ProfileAvatar profile={profile} identity={identity} accountApi={accountApi} large />
          <span className="profile-avatar-edit" aria-hidden="true">
            <svg viewBox="0 0 24 24" fill="none" stroke="currentColor" strokeWidth="2">
              <path d="m15 5 4 4M4 20l4-.8L20 7.2a2.8 2.8 0 0 0-4-4L4.8 15.2Z" />
            </svg>
          </span>
        </button>
        <input
          ref={picker}
          type="file"
          aria-label="头像图片"
          accept={acceptedTypes.join(",")}
          hidden
          onChange={(event) => {
            const selected = event.currentTarget.files?.[0];
            event.currentTarget.value = "";
            if (!selected) return;
            onSelect(selected);
          }}
        />
        {profile.hasAvatar ? (
          <button type="button" className="profile-avatar-reset" disabled={busy} onClick={onRemove}>
            恢复默认头像
          </button>
        ) : null}
      </div>
      <div className="profile-text">
        <p className="profile-name">{profile.displayName}</p>
        <p className="muted">{profile.email}</p>
      </div>
    </div>
  );
}
