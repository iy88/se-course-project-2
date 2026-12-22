package io.github.iy88.project2.account.kernel;

import io.github.iy88.project2.account.kernel.AccountSessionIdentity.AccountStatus;
import io.github.iy88.project2.account.kernel.AccountSessionIdentity.Role;
import io.github.iy88.project2.account.kernel.AccountSessionIdentity.TeacherQualificationStatus;
import io.github.iy88.project2.core.security.access.AccessLevel;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

import com.fasterxml.jackson.annotation.JsonInclude;

public final class AccountLifecycleViews {
    private AccountLifecycleViews() {}

    public record Summary(UUID accountId, String email, String displayName, Role role,
            TeacherQualificationStatus teacherQualificationStatus, AccountStatus accountStatus,
            AccessLevel accessLevel, long revision, Instant createdAt) {}

    public record AdminAccount(UUID accountId, String email, String displayName, Role role,
            TeacherQualificationStatus teacherQualificationStatus, AccountStatus accountStatus,
            String accessLevel, boolean hasAvatar, long revision, Instant createdAt, Instant updatedAt,
            @JsonInclude(JsonInclude.Include.NON_NULL) QuotaSummary quotaSummary) {
        public AdminAccount(UUID accountId, String email, String displayName, Role role,
                TeacherQualificationStatus teacherQualificationStatus, AccountStatus accountStatus,
                String accessLevel, boolean hasAvatar, long revision, Instant createdAt, Instant updatedAt) {
            this(accountId, email, displayName, role, teacherQualificationStatus, accountStatus, accessLevel,
                    hasAvatar, revision, createdAt, updatedAt, null);
        }
    }

    public enum QuotaState {
        UNSTARTED, ACTIVE, FIVE_HOUR_EXHAUSTED, SEVEN_DAY_EXHAUSTED, BOTH_EXHAUSTED, DEBT, EXEMPT
    }

    public record QuotaSummary(String quotaMode, QuotaState quotaState, AdminWindow sevenDay,
            AdminWindow fiveHour, Instant lastConsumedAt) {}

    public record AdminWindow(BigDecimal limit, BigDecimal settledCost, BigDecimal reservedCost,
            BigDecimal remainingCost, Instant windowStartedAt, Instant windowEndsAt, String quotaWindowState) {
        public BigDecimal debt() {
            return settledCost.subtract(limit).max(BigDecimal.ZERO);
        }
    }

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

    public record Applicant(UUID accountId, String displayName, String email, boolean hasAvatar) {}

    public record Decider(UUID accountId, String displayName, Role role) {}

    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record AdminApplication(UUID applicationId, Applicant applicant, ApplicationSource source,
            ApplicationStatus applicationStatus, String statement, String rejectionReason, Instant submittedAt,
            Instant decidedAt, Decider decidedBy, long revision) {}

    public record Decision(AdminApplication application, AdminAccount account) {}

    public enum TeacherInvitationStatus {
        PENDING,
        ACCEPTED,
        CANCELLED,
        EXPIRED
    }

    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record TeacherInvitation(UUID invitationId, String email, TeacherInvitationStatus invitationStatus,
            boolean cancellable, Instant createdAt, Instant expiresAt, Instant acceptedAt, UUID acceptedAccountId) {}

    public record ResultPage<T>(List<T> items, int page, int size, long total) {}

    public record PageQuery(int page, int size, String sortField, boolean descending) {
        public int offset() {
            long offset = (page - 1L) * size;
            return Math.toIntExact(Math.min(offset, Integer.MAX_VALUE));
        }
    }
}
