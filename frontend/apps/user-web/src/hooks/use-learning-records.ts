import { useQuery } from "@tanstack/react-query";
import { api } from "../api";
import type { Identity } from "../identity";
import { learningRecordsQueryKey, type PersonalRecords } from "../learning/records";

export function useLearningRecords(identity: Identity) {
  return useQuery({
    queryKey: [...learningRecordsQueryKey, identity.accountId, identity.session.issuedAt],
    queryFn: ({ signal }) => api.request<PersonalRecords>("/me/learning-records", { signal }),
    staleTime: 0,
    refetchOnMount: true,
  });
}
