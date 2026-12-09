package io.github.iy88.project2.account.teacher;

import io.github.iy88.project2.account.kernel.AccountEntity;
import io.github.iy88.project2.account.kernel.AccountLifecycleViews.AdminApplication;
import io.github.iy88.project2.account.kernel.AccountLifecycleViews.ApplicationSource;
import io.github.iy88.project2.account.kernel.AccountLifecycleViews.ApplicationStatus;
import io.github.iy88.project2.account.kernel.AccountLifecycleViews.MyApplication;
import io.github.iy88.project2.account.kernel.AccountLifecycleViews;
import io.github.iy88.project2.account.kernel.AccountSessionIdentity.Role;

import java.time.Instant;
import java.util.UUID;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.FetchType;
import jakarta.persistence.Id;
import jakarta.persistence.JoinColumn;
import jakarta.persistence.ManyToOne;
import jakarta.persistence.Table;

@Entity
@Table(name = "teacher_qualification_application", schema = "public")
class TeacherApplicationEntity {
    @Id
    private UUID id;

    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "account_id")
    private AccountEntity account;

    @Enumerated(EnumType.STRING)
    private ApplicationSource source;

    @Enumerated(EnumType.STRING)
    @Column(name = "application_status")
    private ApplicationStatus applicationStatus;

    private String statement;

    @Column(name = "rejection_reason")
    private String rejectionReason;

    @Column(name = "submitted_at")
    private Instant submittedAt;

    @Column(name = "decided_at")
    private Instant decidedAt;

    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "decided_by")
    private AccountEntity decider;

    @Enumerated(EnumType.STRING)
    @Column(name = "decided_by_role")
    private Role decidedByRole;

    private long revision;

    protected TeacherApplicationEntity() {}

    TeacherApplicationEntity(AccountEntity account, String statement, ApplicationSource source, Instant now) {
        this.id = UUID.randomUUID();
        this.account = account;
        this.source = source;
        this.applicationStatus = ApplicationStatus.PENDING;
        this.statement = statement;
        this.submittedAt = now;
        this.revision = 1;
    }

    UUID id() {
        return id;
    }

    ApplicationStatus applicationStatus() {
        return applicationStatus;
    }

    long revision() {
        return revision;
    }

    void decide(AccountEntity admin, ApplicationStatus decision, String reason, Instant now) {
        updateDecision(admin, decision, reason, now);
        revision++;
    }

    void approveInvitation(AccountEntity admin, Instant now) {
        updateDecision(admin, ApplicationStatus.APPROVED, null, now);
    }

    private void updateDecision(AccountEntity admin, ApplicationStatus decision, String reason, Instant now) {
        applicationStatus = decision;
        rejectionReason = reason;
        decidedAt = now;
        decider = admin;
        decidedByRole = admin.role();
    }

    MyApplication myView() {
        return new MyApplication(id, applicationStatus, statement, rejectionReason, submittedAt, decidedAt, revision);
    }

    AdminApplication adminView() {
        var currentDecider = decider == null ? null : decider.decider();
        var snapshot = currentDecider == null ? null :
                new AccountLifecycleViews.Decider(currentDecider.accountId(), currentDecider.displayName(), decidedByRole);
        return new AdminApplication(id, account.applicant(), source, applicationStatus, statement, rejectionReason,
                submittedAt, decidedAt, snapshot, revision);
    }
}
