import { useMutation, useQueryClient } from "@tanstack/react-query";
import { useRouter } from "@tanstack/react-router";
import { useState } from "react";
import { api } from "../api";
import {
  clearProtectedCaches,
  identityQueryKey,
  publishIdentityEvent,
  type Identity,
} from "../identity";
import { apiErrorMessage } from "../messages";

/** Owns the sign-out request and its confirmed and failed states for the shell. */
export function useSignOut() {
  const router = useRouter();
  const queryClient = useQueryClient();
  const [error, setError] = useState<string | undefined>(undefined);

  const mutation = useMutation({
    mutationFn: () => api.account.signOut(),
    onSuccess: () => {
      const current = queryClient.getQueryData<Identity | null>(identityQueryKey);
      queryClient.setQueryData(identityQueryKey, null);
      clearProtectedCaches(queryClient);
      queryClient.removeQueries({ queryKey: ["account", "entry-context"] });
      if (current) {
        publishIdentityEvent({ type: "signed-out", issuedAt: current.session.issuedAt });
      }
      setError(undefined);
      void router.navigate({ to: "/sign-in", search: {} });
    },
    onError: (failure: unknown) => {
      // A failed sign-out is not reported as success: the identity stays until the server answers.
      setError(apiErrorMessage(failure, "退出未完成，请重试。"));
    },
  });

  return {
    error,
    isPending: mutation.isPending,
    start: () => mutation.mutate(),
  };
}
