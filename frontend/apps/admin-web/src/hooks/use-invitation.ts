import { useMutation, useQuery, useQueryClient } from "@tanstack/react-query";
import { api } from "../api";
import { protectedQueryKey } from "../identity";
import { apiErrorMessage } from "../messages";
import type { InvitationSearch } from "../search";
import { toast } from "@project2/ui/notifications";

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

export function useCancelTeacherInvitation() {
  const queryClient = useQueryClient();
  return useMutation({
    mutationFn: (invitationId: string) => api.adminAccounts.cancelTeacherInvitation(invitationId),
    onSuccess: () =>
      queryClient.invalidateQueries({
        queryKey: protectedQueryKey("teacher-invitations", "list"),
      }),
    onError: (error) => toast.error(apiErrorMessage(error, "邀请取消失败，请重试。")),
  });
}
