import { ProfileSettings } from "./profile";
import { SecuritySettings, type Reauthenticate } from "./security";
import type { AccountApi, Identity } from "./types";

export { AccountMenu } from "./account-menu";
export { ImageCropper } from "./image-cropper";
export { ProfileAvatar, ProfileSettings, useAccountProfile } from "./profile";
export { SecuritySettings, type Reauthenticate } from "./security";
export {
  accountError,
  asLimit,
  CodeField,
  displayName,
  emailAddress,
  Field,
  FormProblem,
  NewPasswordFields,
  readPassword,
  RegistrationPasswordFields,
  submitValues,
  useAction,
  useCooldown,
  useRequestKeys,
  value,
} from "./form";
export type { AccountApi, Identity } from "./types";

export function AccountSettings({
  identity,
  accountApi,
  onIdentityChanged,
  onReauthenticate,
}: {
  identity: Identity;
  accountApi: AccountApi;
  onIdentityChanged: () => void;
  onReauthenticate: Reauthenticate;
}) {
  return (
    <>
      <ProfileSettings
        identity={identity}
        accountApi={accountApi}
        onIdentityChanged={onIdentityChanged}
      />
      <SecuritySettings
        identity={identity}
        accountApi={accountApi}
        reauthenticate={onReauthenticate}
      />
    </>
  );
}

export { PasswordRecoveryForm } from "./password-recovery";
