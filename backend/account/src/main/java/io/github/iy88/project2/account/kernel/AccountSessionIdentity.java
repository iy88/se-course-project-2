package io.github.iy88.project2.account.kernel;

import io.github.iy88.project2.core.security.access.AccessLevel;

import java.util.Optional;
import java.util.UUID;

public interface AccountSessionIdentity {
    String normalizeEmail(String email);

    // The caller owns the transaction. The account lock must survive until the guard insert commits.
    CredentialCheck verifyForSession(String email, String password);

    Optional<AccountIdentity> findIdentity(UUID accountId);

    sealed interface CredentialCheck permits Verified, Rejected { }

    record Verified(AccountIdentity identity) implements CredentialCheck { }

    enum Rejected implements CredentialCheck {
        INVALID_CREDENTIALS,
        DISABLED
    }

    enum Role {
        STUDENT, TEACHER, ADMIN
    }

    enum TeacherQualificationStatus {
        NONE, PENDING, APPROVED, REJECTED
    }

    enum AccountStatus {
        ENABLED, DISABLED
    }

    record AccountIdentity(UUID accountId, String email, String displayName, Role role,
            TeacherQualificationStatus teacherQualificationStatus, AccountStatus accountStatus, AccessLevel accessLevel,
            long revision, long credentialVersion) { }

    final class Unavailable extends RuntimeException {
        public Unavailable(Throwable cause) {
            super(cause);
        }
    }
}
