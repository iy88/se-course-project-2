package io.github.iy88.project2.account.admin;

import io.github.iy88.project2.account.kernel.AccountEntity;
import io.github.iy88.project2.account.kernel.AccountIdentityEvents;
import io.github.iy88.project2.account.kernel.AccountLifecycleFailure;
import io.github.iy88.project2.account.kernel.AccountLifecycleRepository;
import io.github.iy88.project2.account.kernel.AccountLifecycleRules;
import io.github.iy88.project2.account.kernel.AccountLifecycleViews.AdminAccount;
import io.github.iy88.project2.account.kernel.AccountLifecycleViews.PageQuery;
import io.github.iy88.project2.account.kernel.AccountLifecycleViews.ResultPage;
import io.github.iy88.project2.account.kernel.AccountLifecycleViews.TeacherInvitation;
import io.github.iy88.project2.account.kernel.AccountLifecycleViews.TeacherInvitationStatus;
import io.github.iy88.project2.account.kernel.AccountSessionIdentity.AccountStatus;
import io.github.iy88.project2.account.kernel.AccountSessionIdentity.Role;
import io.github.iy88.project2.account.kernel.AccountSessionIdentity.TeacherQualificationStatus;
import io.github.iy88.project2.account.kernel.LockedAccountPair;
import io.github.iy88.project2.account.session.AccountSessionRevoker;

import java.time.Instant;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;

import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class AccountAdministration {
    private final AccountLifecycleRepository accounts;
    private final AdminAccountRepository adminAccounts;
    private final AdminTeacherInvitationRepository teacherInvitations;
    private final AccountIdentityEvents events;
    private final ObjectProvider<AccountSessionRevoker> revoker;

    AccountAdministration(AccountLifecycleRepository accounts, AdminAccountRepository adminAccounts,
            AdminTeacherInvitationRepository teacherInvitations, AccountIdentityEvents events,
            ObjectProvider<AccountSessionRevoker> revoker) {
        this.accounts = accounts;
        this.adminAccounts = adminAccounts;
        this.teacherInvitations = teacherInvitations;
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
        return adminAccounts.search(new AdminAccountRepository.Search(normalized, role, qualification,
                accountStatus), page);
    }

    @Transactional(readOnly = true)
    public AdminAccount get(UUID id) {
        return adminAccounts.adminView(id);
    }

    @Transactional(readOnly = true)
    public ResultPage<TeacherInvitation> teacherInvitations(TeacherInvitationStatus status, PageQuery page) {
        return teacherInvitations.search(status, page);
    }

    @Transactional
    public AdminAccount setStatus(UUID actorId, UUID accountId, AccountStatus target, Long revision, String reason) {
        var pair = LockedAccountPair.load(accounts, actorId, accountId);
        var account = pair.target();
        AccountLifecycleRules.requireAdmin(pair.actor());
        if (account.role() == Role.ADMIN && target == AccountStatus.DISABLED) {
            throw new AccountLifecycleFailure(403, "ADMIN_ACCOUNT_DISABLE_FORBIDDEN", "Administrators remain enabled.");
        }
        AccountLifecycleRules.requireRevision(revision, account.revision(),
                Map.of("revision", account.revision(), "accountStatus", account.accountStatus()));
        var previous = account.accountStatus();
        if (previous == target) {
            return account.adminView();
        }
        String auditReason = reason == null
                ? (target == AccountStatus.DISABLED ? "账号停用" : "账号启用")
                : AccountLifecycleRules.requiredText(reason, "reason", 500);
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

}
