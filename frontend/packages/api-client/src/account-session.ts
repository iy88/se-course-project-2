import type { components } from "@project2/contracts";
import { ApiError } from "#api-error";
import type { AccountRequest } from "./api-types";

type Schemas = components["schemas"];

export function accountSessionMethods(request: AccountRequest) {
  const entryContext = () => request<Schemas["EntryContext"]>("/account/entry-context");

  async function signIn(
    body: Schemas["SignInRequest"],
    entryToken: string,
    refreshEntry = entryContext,
  ) {
    const submit = (token: string) =>
      request<Schemas["IdentityView"]>("/account/session", {
        method: "POST",
        body,
        csrf: { entryToken: token },
        handleUnauthorized: false,
      });
    try {
      return await submit(entryToken);
    } catch (error) {
      if (!(error instanceof ApiError && error.status === 403 && error.code === "CSRF_INVALID")) {
        throw error;
      }
      const fresh = await refreshEntry();
      return submit(fresh.csrfToken);
    }
  }

  return {
    entryContext,
    session: () =>
      request<Schemas["IdentityView"]>("/account/session", {
        handleUnauthorized: false,
      }),
    signIn,
    signOut: () => request<void>("/account/session", { method: "DELETE", csrf: "origin-only" }),
  };
}
