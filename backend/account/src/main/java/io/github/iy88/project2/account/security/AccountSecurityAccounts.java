package io.github.iy88.project2.account.security;

import io.github.iy88.project2.account.verification.AccountEmailCodes;

import java.time.Instant;
import java.util.Optional;
import java.util.UUID;

/** Account-owned persistence used by the security module in a shared transaction. */
public interface AccountSecurityAccounts {
    Optional<CredentialState> findByEmail(String email);
    Optional<CredentialState> lockByEmail(String email);
    Optional<CredentialState> lockById(UUID accountId);
    boolean currentPasswordMatches(UUID accountId, String password);
    void changePassword(UUID accountId, String newPassword);
    void changeEmail(UUID accountId, String newEmail);
    Optional<Invitation> findActiveInvitation(String email, AccountEmailCodes.Purpose purpose);
    Optional<Invitation> findRenewableInvitation(String email, AccountEmailCodes.Purpose purpose,
            UUID invitationId, Instant now, Instant retainedAfter);
    Optional<Invitation> renewExpiredInvitation(String email, AccountEmailCodes.Purpose purpose,
            UUID invitationId, Instant now, Instant retainedAfter, Instant expiresAt);
    boolean emailUnavailable(String email);
    void lockEmail(String email);

    record CredentialState(UUID accountId, String email, boolean enabled, boolean verified, long credentialVersion) { }

    record Invitation(UUID invitationId, Instant expiresAt) { }
}
