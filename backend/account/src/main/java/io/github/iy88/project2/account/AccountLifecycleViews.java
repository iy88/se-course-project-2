package io.github.iy88.project2.account;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

import com.fasterxml.jackson.annotation.JsonInclude;
import io.github.iy88.project2.account.AccountSessionIdentity.AccountStatus;
import io.github.iy88.project2.account.AccountSessionIdentity.Role;
import io.github.iy88.project2.account.AccountSessionIdentity.TeacherQualificationStatus;
import io.github.iy88.project2.core.security.AccessLevel;

public final class AccountLifecycleViews {
    private AccountLifecycleViews() {}

    public record Summary(UUID accountId, String email, String displayName, Role role,
            TeacherQualificationStatus teacherQualificationStatus, AccountStatus accountStatus,
            AccessLevel accessLevel, long revision, Instant createdAt) {}

    public record AdminAccount(UUID accountId, String email, String displayName, Role role,
            TeacherQualificationStatus teacherQualificationStatus, AccountStatus accountStatus,
            String accessLevel, long revision, Instant createdAt, Instant updatedAt) {}

    public record Profile(UUID accountId, String displayName, String email, Instant emailVerifiedAt,
            boolean hasAvatar, long revision) {}

    public enum ApplicationStatus {
        PENDING,
        APPROVED,
        REJECTED
    }

    public enum ApplicationSource {
        SELF_APPLIED,
        ADMIN_CREATED
    }

    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record MyApplication(UUID applicationId, ApplicationStatus applicationStatus, String statement,
            String rejectionReason, Instant submittedAt, Instant decidedAt, long revision) {}

    public record Applicant(UUID accountId, String displayName, String email) {}

    public record Decider(UUID accountId, String displayName, Role role) {}

    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record AdminApplication(UUID applicationId, Applicant applicant, ApplicationSource source,
            ApplicationStatus applicationStatus, String statement, String rejectionReason, Instant submittedAt,
            Instant decidedAt, Decider decidedBy, long revision) {}

    public record Decision(AdminApplication application, AdminAccount account) {}

    public record Invitation(UUID invitationId, String status, Instant expiresAt) {}

    public record ResultPage<T>(List<T> items, int page, int size, long total) {}

    public record PageQuery(int page, int size, String sortField, boolean descending) {
        public int offset() {
            long offset = (page - 1L) * size;
            return Math.toIntExact(Math.min(offset, Integer.MAX_VALUE));
        }
    }
}
