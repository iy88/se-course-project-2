package io.github.iy88.project2.account.verification;

import java.time.Instant;
import java.util.Optional;
import java.util.UUID;

/** Security operations that join the surrounding account transaction on success. */
public interface AccountEmailCodes {
    enum Purpose { REGISTER, INVITE_TEACHER, INVITE_ADMIN, PASSWORD_RESET, EMAIL_CHANGE }

    /** A lookup hint; activation rechecks the invitation and credential while holding their locks. */
    record InvitationCredential(String email, Purpose purpose, UUID invitationId) { }

    /**
     * A retained invitation token, including one whose credential expiry has passed.
     * The owner must still be an active, unconsumed invitation row.
     */
    record InvitationState(String email, Purpose purpose, UUID invitationId, Instant expiresAt, boolean expired) { }

    void checkInvitationEntryLimit(String entryNonce, String ip);

    void checkInvitationEmailLimit(String email);

    Optional<InvitationCredential> findInvitation(String token);

    Optional<InvitationState> invitationState(String token);

    /** Renews an expired PENDING invitation and replaces its token within the retention window. */
    long resendExpiredInvitation(String token, String email, String entryNonce, String clientIp);

    boolean consumeInvitation(InvitationCredential credential, String entryNonce, String token);

    void revokeInvitation(UUID invitationId, Instant now);

    long resendAfterSeconds(Purpose purpose);

    String entryNonce(String token, String csrf);

    void checkEntryMutationLimit(String entryNonce, String ip, String email);

    boolean consumeEntry(String email, Purpose purpose, UUID invitationId, String entryNonce, String code);

    void initialInvitation(String email, Purpose purpose, UUID invitationId, Instant expiresAt);
}
