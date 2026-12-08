import { useMutation } from "@tanstack/react-query";
import { api } from "../api";

/**
 * Invites a teacher address. A 202 means the request was accepted and the mail is delivered
 * asynchronously. Only the invited person can request a new link from their own activation entry.
 */
export function useInviteTeacher() {
  return useMutation({
    mutationFn: (email: string) => api.adminAccounts.inviteTeacher({ email }),
  });
}
