package io.github.iy88.project2.account.admin;

import io.github.iy88.project2.core.recovery.RecoveryChange;
import io.github.iy88.project2.core.recovery.RecoveryChange.Action;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.context.ApplicationEventPublisherAware;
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
import io.github.iy88.project2.account.verification.AccountEmailCodes;

import io.github.iy88.project2.account.kernel.AccountLifecycleViews.QuotaState;

import java.time.Instant;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class AccountAdministration implements ApplicationEventPublisherAware {
    private ApplicationEventPublisher changesPublisher;

    @Override
    public void setApplicationEventPublisher(ApplicationEventPublisher publisher) {
        changesPublisher = publisher;
    }

    private void registerChange(RecoveryChange change) {
        if (changesPublisher != null) {
            changesPublisher.publishEvent(change);
        }
    }

    private final AccountLifecycleRepository accounts;
    private final AdminAccountRepository adminAccounts;
    private final AdminTeacherInvitationRepository teacherInvitations;
    private final AccountIdentityEvents events;
    private final AccountSessionRevoker revoker;
    private final AccountEmailCodes codes;

    AccountAdministration(AccountLifecycleRepository accounts, AdminAccountRepository adminAccounts,
            AdminTeacherInvitationRepository teacherInvitations, AccountIdentityEvents events,
            AccountSessionRevoker revoker, AccountEmailCodes codes) {
        this.accounts = accounts;
        this.adminAccounts = adminAccounts;
        this.teacherInvitations = teacherInvitations;
        this.events = events;
        this.revoker = revoker;
        this.codes = codes;
    }

    @Transactional(readOnly = true)
    public ResultPage<AdminAccount> search(String query, Role role, TeacherQualificationStatus qualification,
            AccountStatus accountStatus, PageQuery page) {
        return search(query, role, qualification, accountStatus, null, null, page);
    }

    @Transactional(readOnly = true)
    public ResultPage<AdminAccount> search(String query, Role role, TeacherQualificationStatus qualification,
            AccountStatus accountStatus, QuotaState quotaState, Boolean active, PageQuery page) {
        String normalized = query == null || query.isBlank() ? null : query.strip().toLowerCase(Locale.ROOT);
        if (normalized != null && (normalized.codePointCount(0, normalized.length()) < 2 || normalized.length() > 254)) {
            throw AccountLifecycleFailure.input("query");
        }
        return adminAccounts.search(new AdminAccountRepository.Search(normalized, role, qualification,
                accountStatus, quotaState, active), page);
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
    public TeacherInvitation cancelTeacherInvitation(UUID actorId, UUID invitationId) {
        AccountLifecycleRules.requireAdmin(accounts.requireAccount(actorId, false));
        var target = accounts.invitationTarget(invitationId)
                .filter(invitation -> invitation.invitationRole() == Role.TEACHER)
                .orElseThrow(() -> new AccountLifecycleFailure(404, "INVITATION_NOT_FOUND",
                        "Teacher invitation not found."));
        accounts.lockEmail(target.email());
        AccountLifecycleRules.requireAdmin(accounts.requireAccount(actorId, true));
        // The invitation is loaded once, under the email lock: an acceptance committed while this
        // transaction waited for the lock is observed instead of being overwritten from a stale read.
        var invitation = accounts.invitation(invitationId, true)
                .orElseThrow(() -> new AccountLifecycleFailure(404, "INVITATION_NOT_FOUND",
                        "Teacher invitation not found."));
        if ("CANCELLED".equals(invitation.invitationStatus())) {
            return invitation.view(Instant.now());
        }
        if (!"PENDING".equals(invitation.invitationStatus())) {
            throw new AccountLifecycleFailure(409, "INVITATION_NOT_PENDING",
                    "Only a pending teacher invitation can be cancelled.");
        }
        Instant now = Instant.now();
        codes.revokeInvitation(invitationId, now);
        invitation.cancel();
        return invitation.view(now);
    }

    @Transactional(propagation = org.springframework.transaction.annotation.Propagation.MANDATORY)
    public void restoreStatus(RecoveryChange change) {
        var pair = LockedAccountPair.load(accounts, change.actor(), change.target());
        var account = pair.target();
        var decision = java.util.Objects.requireNonNull(change.decision(), "Missing status decision");
        AccountLifecycleRules.requireAdmin(pair.actor());
        if (account.revision() != change.revision() || account.role() == Role.ADMIN) {
            throw new IllegalStateException("Account recovery revision mismatch");
        }
        var target = change.action() == Action.DISABLE ? AccountStatus.DISABLED : AccountStatus.ENABLED;
        if (account.accountStatus() == target || !"ADMIN".equals(decision.reviewerRole())) {
            throw new IllegalStateException("Account recovery decision mismatch");
        }
        applyStatus(pair, target, decision.reason(), change.occurredAt());
    }

    private void applyStatus(LockedAccountPair pair, AccountStatus target, String auditReason, Instant now) {
        var account = pair.target();
        var previous = account.accountStatus();
        account.changeStatus(target, now);
        if (target == AccountStatus.DISABLED) {
            revoker.revokeAll(account.id());
        }
        events.statusChange(account, pair.actor(), previous, auditReason, now);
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
            return adminAccounts.adminView(account.id());
        }
        String auditReason = reason == null
                ? (target == AccountStatus.DISABLED ? "账号停用" : "账号启用")
                : AccountLifecycleRules.requiredText(reason, "reason", 500);
        Instant now = Instant.now();
        registerChange(new RecoveryChange(UUID.randomUUID(),
                target == AccountStatus.DISABLED ? Action.DISABLE : Action.ENABLE, actorId, accountId,
                null, account.revision(), now, new RecoveryChange.Decision(null, "ADMIN", auditReason, null, null)));
        applyStatus(pair, target, auditReason, now);
        return adminAccounts.adminView(account.id());
    }

}
