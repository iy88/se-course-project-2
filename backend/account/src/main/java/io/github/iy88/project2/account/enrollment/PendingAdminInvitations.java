package io.github.iy88.project2.account.enrollment;

import io.github.iy88.project2.account.kernel.AccountLifecycleRepository;
import io.github.iy88.project2.account.verification.AccountEmailCodes.Purpose;
import io.github.iy88.project2.account.verification.AccountEmailCodes;

import java.time.Instant;

import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class PendingAdminInvitations {
    private final AccountLifecycleRepository accounts;
    private final ObjectProvider<AccountEmailCodes> codes;

    PendingAdminInvitations(AccountLifecycleRepository accounts, ObjectProvider<AccountEmailCodes> codes) {
        this.accounts = accounts;
        this.codes = codes;
    }

    @Transactional
    public void enqueueOne() {
        AccountEmailCodes port = codes.getIfAvailable();
        if (port == null) {
            return;
        }
        accounts.nextPendingAdminInvitation().ifPresent(candidate -> {
            accounts.lockEmail(candidate.email());
            var invitation = accounts.lockPendingAdminInvitation(candidate.id()).orElse(null);
            if (invitation == null) {
                return;
            }
            port.initialInvitation(invitation.email(), Purpose.INVITE_ADMIN, invitation.id(),
                    invitation.expiresAt());
            invitation.markInitialDeliveryQueued(Instant.now());
        });
    }
}
