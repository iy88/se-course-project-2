package io.github.iy88.project2.account.security;

import io.github.iy88.project2.account.kernel.AccountEntity;
import io.github.iy88.project2.account.kernel.AccountLifecycleRepository;
import io.github.iy88.project2.account.kernel.AccountLifecycleRules;
import io.github.iy88.project2.account.kernel.AccountSessionIdentity.Role;
import io.github.iy88.project2.account.verification.AccountEmailCodes;

import java.time.Instant;
import java.util.Optional;
import java.util.UUID;

import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

@Component
class AccountSecurityAccountsAdapter implements AccountSecurityAccounts {
    private final AccountLifecycleRepository accounts;

    AccountSecurityAccountsAdapter(AccountLifecycleRepository accounts) {
        this.accounts = accounts;
    }

    @Override
    public Optional<CredentialState> findByEmail(String email) {
        return accounts.accountByEmail(email, false).map(AccountSecurityAccountsAdapter::credentialState);
    }

    @Override
    @Transactional(propagation = Propagation.MANDATORY)
    public Optional<CredentialState> lockByEmail(String email) {
        return accounts.accountByEmail(email, true).map(AccountSecurityAccountsAdapter::credentialState);
    }

    @Override
    @Transactional(propagation = Propagation.MANDATORY)
    public Optional<CredentialState> lockById(UUID accountId) {
        return accounts.account(accountId, true).map(AccountSecurityAccountsAdapter::credentialState);
    }

    private static CredentialState credentialState(AccountEntity account) {
        return new CredentialState(account.id(), account.email(), account.enabled(), account.emailVerified(),
                account.credentialVersion());
    }

    @Override
    public boolean currentPasswordMatches(UUID accountId, String password) {
        return accounts.account(accountId, false).filter(account -> account.matches(password)).isPresent();
    }

    @Override
    @Transactional(propagation = Propagation.MANDATORY)
    public void changePassword(UUID accountId, String newPassword) {
        AccountEntity account = accounts.requireAccount(accountId, true);
        AccountLifecycleRules.requireEnabled(account);
        account.changePassword(AccountLifecycleRules.encodePassword(newPassword), Instant.now());
    }

    @Override
    @Transactional(propagation = Propagation.MANDATORY)
    public void changeEmail(UUID accountId, String newEmail) {
        AccountEntity account = accounts.requireAccount(accountId, true);
        AccountLifecycleRules.requireEnabled(account);
        account.changeEmail(newEmail, Instant.now());
    }

    @Override
    public Optional<Invitation> findActiveInvitation(String email, AccountEmailCodes.Purpose purpose) {
        Role role = switch (purpose) {
            case INVITE_TEACHER -> Role.TEACHER;
            case INVITE_ADMIN -> Role.ADMIN;
            default -> null;
        };
        return accounts.activeInvitation(email, false, Instant.now()).filter(invitation -> invitation.role() == role)
                .map(invitation -> new Invitation(invitation.id(), invitation.expiresAt()));
    }

    @Override
    public boolean emailUnavailable(String email) {
        return accounts.accountByEmail(email, false).isPresent()
                || accounts.activeInvitation(email, false, Instant.now()).isPresent();
    }

    @Override
    @Transactional(propagation = Propagation.MANDATORY)
    public void lockEmail(String email) {
        accounts.lockEmail(email);
    }
}
