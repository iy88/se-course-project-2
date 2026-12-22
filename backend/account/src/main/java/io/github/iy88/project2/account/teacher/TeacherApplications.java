package io.github.iy88.project2.account.teacher;

import io.github.iy88.project2.account.admin.AdminAccountRepository;
import io.github.iy88.project2.account.kernel.AccountEntity;
import io.github.iy88.project2.account.kernel.AccountIdentityEvents;
import io.github.iy88.project2.account.kernel.AccountLifecycleFailure;
import io.github.iy88.project2.account.kernel.AccountLifecycleRepository;
import io.github.iy88.project2.account.kernel.AccountLifecycleRules;
import io.github.iy88.project2.account.kernel.AccountLifecycleViews.AdminApplication;
import io.github.iy88.project2.account.kernel.AccountLifecycleViews.ApplicationSource;
import io.github.iy88.project2.account.kernel.AccountLifecycleViews.ApplicationStatus;
import io.github.iy88.project2.account.kernel.AccountLifecycleViews.Decision;
import io.github.iy88.project2.account.kernel.AccountLifecycleViews.MyApplication;
import io.github.iy88.project2.account.kernel.AccountLifecycleViews.PageQuery;
import io.github.iy88.project2.account.kernel.AccountLifecycleViews.ResultPage;
import io.github.iy88.project2.account.kernel.AccountSessionIdentity.Role;
import io.github.iy88.project2.account.kernel.AccountSessionIdentity.TeacherQualificationStatus;
import io.github.iy88.project2.account.kernel.LockedAccountPair;

import java.time.Instant;
import java.util.Map;
import java.util.UUID;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class TeacherApplications {
    private final AccountLifecycleRepository accounts;
    private final TeacherApplicationRepository applications;
    private final AccountIdentityEvents events;
    private final AdminAccountRepository adminAccounts;

    TeacherApplications(AccountLifecycleRepository accounts, TeacherApplicationRepository applications,
            AccountIdentityEvents events, AdminAccountRepository adminAccounts) {
        this.accounts = accounts;
        this.applications = applications;
        this.events = events;
        this.adminAccounts = adminAccounts;
    }

    @Transactional
    public MyApplication submit(UUID accountId, String rawStatement) {
        String statement = AccountLifecycleRules.requiredText(rawStatement, "statement", 2000);
        AccountEntity account = accounts.requireAccount(accountId, true);
        AccountLifecycleRules.requireEnabled(account);
        if (account.role() != Role.STUDENT) {
            throw AccountLifecycleRules.conflict("QUALIFICATION_ALREADY_APPROVED", "Teacher access already exists.");
        }
        applications.pending(accountId).ifPresent(id -> {
            throw new AccountLifecycleFailure(409, "TEACHER_APPLICATION_PENDING", "An application is pending.",
                    Map.of("applicationId", id));
        });
        Instant now = Instant.now();
        var application = new TeacherApplicationEntity(account, statement, ApplicationSource.SELF_APPLIED, now);
        account.changeQualification(TeacherQualificationStatus.PENDING, now);
        accounts.create(application);
        return application.myView();
    }

    @Transactional(readOnly = true)
    public ResultPage<MyApplication> mine(UUID accountId, PageQuery page) {
        return applications.mine(accountId, page);
    }

    @Transactional(readOnly = true)
    public ResultPage<AdminApplication> queue(ApplicationStatus status, PageQuery page) {
        return applications.queue(status, page);
    }

    @Transactional(readOnly = true)
    public AdminApplication detail(UUID applicationId) {
        return applications.require(applicationId, false).adminView();
    }

    @Transactional
    public Decision decide(UUID actorId, UUID applicationId, Long revision, String rawReason, boolean approve) {
        String reason = approve ? null : AccountLifecycleRules.requiredText(rawReason, "reason", 500);
        UUID targetId = applications.owner(applicationId);
        LockedAccountPair pair = LockedAccountPair.load(accounts, actorId, targetId);
        AccountLifecycleRules.requireAdmin(pair.actor());
        var application = applications.require(applicationId, true);
        AccountLifecycleRules.requireRevision(revision, application.revision(),
                Map.of("revision", application.revision(), "applicationStatus", application.applicationStatus()));
        if (application.applicationStatus() != ApplicationStatus.PENDING) {
            throw AccountLifecycleRules.conflict("TEACHER_APPLICATION_NOT_PENDING", "This application was decided.");
        }
        Instant now = Instant.now();
        var account = pair.target();
        var decision = approve ? ApplicationStatus.APPROVED : ApplicationStatus.REJECTED;
        application.decide(pair.actor(), decision, reason, now);
        account.changeQualification(approve ? TeacherQualificationStatus.APPROVED : TeacherQualificationStatus.REJECTED,
                now);
        events.identityChange(account, "QUALIFICATION_" + decision.name(),
                approve ? "教师资格批准" : reason, now);
        return new Decision(application.adminView(), adminAccounts.adminView(account.id()));
    }

    public void recordTeacherInvitation(AccountEntity teacher, AccountEntity inviter, Instant now) {
        var application = new TeacherApplicationEntity(teacher, null, ApplicationSource.ADMIN_CREATED, now);
        application.approveInvitation(inviter, now);
        accounts.create(application);
        events.identityChange(teacher, "QUALIFICATION_APPROVED", "管理员直接创建教师", now);
    }
}
