import { useMutation, useQueryClient } from "@tanstack/react-query";
import { useRouter } from "@tanstack/react-router";
import { toast } from "@project2/ui/notifications";
import { api } from "../api";
import {
  clearProtectedCaches,
  identityQueryKey,
  publishIdentityEvent,
  type Identity,
} from "../identity";
import { signOutErrorMessage } from "../messages";
import { clearReadingCaches } from "../reading/section-cache";

/** Identifies the sign-out mutation so searches can pause until navigation finishes. */
export const signOutMutationKey = ["account", "sign-out"] as const;

/** Owns the sign-out request and its confirmed/failed states for the shell. */
export function useSignOut() {
  const router = useRouter();
  const queryClient = useQueryClient();

  const mutation = useMutation({
    mutationKey: signOutMutationKey,
    mutationFn: () => api.account.signOut(),
    onSuccess: async () => {
      const current = queryClient.getQueryData<Identity | null>(identityQueryKey);
      queryClient.setQueryData(identityQueryKey, null);
      clearProtectedCaches(queryClient);
      queryClient.removeQueries({ queryKey: ["account", "entry-context"] });
      clearReadingCaches();
      if (current) {
        publishIdentityEvent({ type: "signed-out", issuedAt: current.session.issuedAt });
      }
      // Stay pending until the public page is on screen, so no search starts for the cleared
      // identity on the way out.
      await router.navigate({ to: "/" });
    },
    onError: (failure) => {
      // A failed sign-out is not reported as success: the identity stays until the server answers.
      toast.error(signOutErrorMessage(failure), { id: "sign-out" });
    },
  });

  return {
    isPending: mutation.isPending,
    start: () => mutation.mutate(),
  };
}
