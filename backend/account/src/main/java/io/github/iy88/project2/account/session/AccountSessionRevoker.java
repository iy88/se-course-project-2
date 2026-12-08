package io.github.iy88.project2.account.session;

import java.util.UUID;

/** Revoke account sessions within the caller's account-lock transaction. */
public interface AccountSessionRevoker {
    void revokeAll(UUID accountId);
}
