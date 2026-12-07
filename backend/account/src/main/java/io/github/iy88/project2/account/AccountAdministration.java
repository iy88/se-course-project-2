package io.github.iy88.project2.account;

import java.time.Instant;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;

import io.github.iy88.project2.account.AccountLifecycleViews.AdminAccount;
import io.github.iy88.project2.account.AccountLifecycleViews.PageQuery;
import io.github.iy88.project2.account.AccountLifecycleViews.ResultPage;
import io.github.iy88.project2.account.AccountSessionIdentity.AccountStatus;
import io.github.iy88.project2.account.AccountSessionIdentity.Role;
import io.github.iy88.project2.account.AccountSessionIdentity.TeacherQualificationStatus;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class AccountAdministration {
    private final AccountLifecycleRepository accounts;
    private final AccountIdentityEvents events;
    private final ObjectProvider<AccountSessionRevoker> revoker;

    AccountAdministration(AccountLifecycleRepository accounts, AccountIdentityEvents events,
            ObjectProvider<AccountSessionRevoker> revoker) {
        this.accounts = accounts;
        this.events = events;
        this.revoker = revoker;
    }

    @Transactional(readOnly = true)
    public ResultPage<AdminAccount> search(String query, Role role, TeacherQualificationStatus qualification,
            AccountStatus accountStatus, PageQuery page) {
        String normalized = query == null || query.isBlank() ? null : query.strip().toLowerCase(Locale.ROOT);
        if (normalized != null && normalized.length() > 254) {
            throw AccountLifecycleFailure.input("query");
        }
        return accounts.search(new AccountLifecycleRepository.Search(normalized, role, qualification, accountStatus), page);
    }

    @Transactional(readOnly = true)
    public AdminAccount get(UUID id) {
        return accounts.adminView(id);
    }

    @Transactional
    public AdminAccount setStatus(UUID actorId, UUID accountId, AccountStatus target, Long revision, String reason) {
        var pair = LockedAccountPair.load(accounts, actorId, accountId);
        var account = pair.target();
        requireAdmin(pair.actor());
        if (account.role() == Role.ADMIN && target == AccountStatus.DISABLED) {
            throw new AccountLifecycleFailure(403, "ADMIN_ACCOUNT_DISABLE_FORBIDDEN", "Administrators remain enabled.");
        }
        AccountLifecycleRules.requireRevision(revision, account.revision(),
                Map.of("revision", account.revision(), "accountStatus", account.accountStatus()));
        var previous = account.accountStatus();
        if (previous == target) {
            return account.adminView();
        }
        String auditReason = reason == null || reason.isBlank()
                ? (target == AccountStatus.DISABLED ? "账号停用" : "账号启用")
                : AccountLifecycleRules.requiredText(reason, "reason", 1000);
        Instant now = Instant.now();
        account.changeStatus(target, now);
        if (target == AccountStatus.DISABLED) {
            AccountSessionRevoker sessions = revoker.getIfAvailable();
            if (sessions == null) {
                throw AccountLifecycleFailure.unavailable();
            }
            sessions.revokeAll(account.id());
        }
        events.statusChange(account, pair.actor(), previous, auditReason, now);
        return account.adminView();
    }

    static void requireAdmin(AccountEntity actor) {
        if (actor.role() != Role.ADMIN || !actor.enabled()) {
            throw new AccountLifecycleFailure(403, "FORBIDDEN", "Permission denied.");
        }
    }
}
