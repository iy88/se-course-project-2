import { toast } from "@project2/ui/notifications";
import {
  ApiError,
  courseDetailRoute,
  courseHref,
  courseSectionRoute,
  parseCourseReadingPath,
} from "@project2/api-client";
import { useRef, useState } from "react";
import { useMutation, useQuery, useQueryClient } from "@tanstack/react-query";
import { useRouter } from "@tanstack/react-router";
import { api } from "../api";
import {
  canUse,
  clearProtectedCaches,
  entryContextQuery,
  identityQueryKey,
  publishIdentityEvent,
  resolvePostLoginPath,
  type Identity,
} from "../identity";
import { signInErrorMessage } from "../messages";

/** Form state, validation and the sign-in request for the login page. */
export function useSignInForm(redirectTo: string | undefined) {
  const router = useRouter();
  const queryClient = useQueryClient();
  const [email, setEmail] = useState("");
  const [password, setPassword] = useState("");
  const errorToast = useRef<string | number>(undefined);
  const [entryExpired, setEntryExpired] = useState(false);

  const entryContext = useQuery(entryContextQuery);
  const limits = entryContext.data?.limits ?? {};
  const passwordMinLength =
    typeof limits.passwordMinLength === "number" ? limits.passwordMinLength : undefined;

  const signIn = useMutation({
    mutationFn: async () => {
      if (!entryContext.data) {
        throw new Error("Entry context is not available.");
      }
      return api.account.signIn({ email, password }, entryContext.data.csrfToken, () =>
        queryClient.fetchQuery({ ...entryContextQuery, staleTime: 0 }),
      );
    },
    onSuccess: (identity: Identity) => {
      clearProtectedCaches(queryClient);
      queryClient.setQueryData(identityQueryKey, identity);
      publishIdentityEvent({ type: "signed-in", issuedAt: identity.session.issuedAt });
      setEntryExpired(false);
      const target = parseCourseReadingPath(redirectTo);
      const route = target?.sectionId ? courseSectionRoute : courseDetailRoute;
      const routesByPath = router.routesByPath as Record<
        string,
        { options: { staticData?: { courseReadingMounted?: boolean } } }
      >;
      const courseReadingMounted =
        routesByPath[route]?.options.staticData?.courseReadingMounted === true;
      if (target && courseReadingMounted) {
        if (canUse(identity, "student")) {
          void router.navigate({ href: courseHref(target.courseId, target.sectionId) });
        } else {
          void router.navigate({ to: "/forbidden" });
        }
      } else {
        void router.navigate({ href: resolvePostLoginPath(identity, redirectTo) });
      }
    },
    // Only an expired entry token has a useful next step; credential, disabled and rate-limit
    // failures ask the visitor to act on the form itself.
    onError: (error) => {
      errorToast.current = toast.error(signInErrorMessage(error));
      setEntryExpired(error instanceof ApiError && error.code === "CSRF_INVALID");
    },
  });

  function clearError() {
    if (errorToast.current !== undefined) toast.dismiss(errorToast.current);
    setEntryExpired(false);
  }

  function submit(event: React.FormEvent<HTMLFormElement>) {
    event.preventDefault();
    clearError();
    signIn.mutate();
  }

  function refreshEntryContext() {
    queryClient.removeQueries({ queryKey: entryContextQuery.queryKey });
    clearError();
    void entryContext.refetch();
  }

  return {
    email,
    password,
    setEmail,
    setPassword,
    entryExpired,
    entryContext,
    signingIn: signIn.isPending,
    passwordMinLength,
    submit,
    refreshEntryContext,
  };
}
