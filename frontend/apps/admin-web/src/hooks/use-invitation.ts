import { useMutation, useQuery, useQueryClient } from "@tanstack/react-query";
import { api } from "../api";
import { protectedQueryKey } from "../identity";
import type { InvitationSearch } from "../search";

export function teacherInvitationsQueryKey(search: InvitationSearch) {
  return protectedQueryKey("teacher-invitations", "list", search);
}

export function useTeacherInvitations(search: InvitationSearch) {
  return useQuery({
    queryKey: teacherInvitationsQueryKey(search),
    queryFn: () => api.adminAccounts.listTeacherInvitations(search),
    placeholderData: (previousData) => previousData,
    retry: false,
  });
}

/**
 * Invites a teacher address. A 202 means the request was accepted and the mail is delivered
 * asynchronously. Only the invited person can request a new link from their own activation entry.
 */
export function useInviteTeacher() {
  const queryClient = useQueryClient();
  return useMutation({
    mutationFn: (email: string) => api.adminAccounts.inviteTeacher({ email }),
    onSuccess: () =>
      queryClient.invalidateQueries({
        queryKey: protectedQueryKey("teacher-invitations", "list"),
      }),
  });
}
