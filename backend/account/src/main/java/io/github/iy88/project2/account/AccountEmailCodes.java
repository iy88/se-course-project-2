package io.github.iy88.project2.account;

import java.time.Instant;
import java.util.UUID;

/** Security operations that join the surrounding account transaction on success. */
public interface AccountEmailCodes {
    enum Purpose { REGISTER, INVITE_TEACHER, INVITE_ADMIN, PASSWORD_RESET, EMAIL_CHANGE }

    String entryNonce(String token, String csrf);

    void checkEntryMutationLimit(String entryNonce, String ip, String email);

    boolean consumeEntry(String email, Purpose purpose, UUID invitationId, String entryNonce, String code);

    void initialInvitation(String email, Purpose purpose, UUID invitationId, Instant expiresAt);
}
