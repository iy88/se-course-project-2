import { useMutation } from "@tanstack/react-query";
import { api } from "../api";

/** Invites a teacher address. The server answers 202 with the invitation the operator can follow. */
export function useInviteTeacher() {
  return useMutation({
    mutationFn: (email: string) => api.adminAccounts.inviteTeacher({ email }),
  });
}

type ResendInput = { email: string; entryToken: string };

/**
 * Re-sends the invitation code through the shared entry verification endpoint, which publishes the
 * remaining cooldown in seconds; the page never guesses that waiting time itself.
 */
export function useResendInvitationCode() {
  return useMutation({
    mutationFn: ({ email, entryToken }: ResendInput) =>
      api.account.requestEntryCode({ email, purpose: "INVITE_TEACHER" }, entryToken),
  });
}
