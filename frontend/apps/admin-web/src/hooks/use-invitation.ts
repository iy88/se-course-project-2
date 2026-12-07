import { useMutation } from "@tanstack/react-query";
import { api } from "../api";

/**
 * Invites a teacher address. A 202 means the request was accepted and the mail is delivered
 * asynchronously; resending the code belongs to the invited person's activation entry, because the
 * entry context that authorises A-18 is bound to the browser that requested it.
 */
export function useInviteTeacher() {
  return useMutation({
    mutationFn: (email: string) => api.adminAccounts.inviteTeacher({ email }),
  });
}
