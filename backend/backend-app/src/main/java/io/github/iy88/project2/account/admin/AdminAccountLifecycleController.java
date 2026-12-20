package io.github.iy88.project2.account.admin;

import io.github.iy88.project2.account.support.AccountLifecycleApi;

import io.github.iy88.project2.account.kernel.AccountLifecycleViews.AdminAccount;
import io.github.iy88.project2.account.kernel.AccountLifecycleViews.ResultPage;
import io.github.iy88.project2.account.kernel.AccountLifecycleViews.TeacherInvitation;
import io.github.iy88.project2.account.kernel.AccountLifecycleViews.TeacherInvitationStatus;
import io.github.iy88.project2.account.kernel.AccountSessionIdentity.AccountStatus;
import io.github.iy88.project2.account.kernel.AccountSessionIdentity.Role;
import io.github.iy88.project2.account.kernel.AccountSessionIdentity.TeacherQualificationStatus;
import io.github.iy88.project2.account.admin.AccountAdministration;
import io.github.iy88.project2.account.enrollment.AccountEnrollment;
import io.github.iy88.project2.account.profile.AvatarUploads;
import io.github.iy88.project2.account.profile.AvatarUploads.ReadUrl;
import io.github.iy88.project2.account.support.AccountLifecycleRequests;
import io.github.iy88.project2.core.security.access.AccessLevel;
import io.github.iy88.project2.core.security.session.SessionAccess.Identity;
import io.github.iy88.project2.http.ApiAccess;
import io.github.iy88.project2.http.PaginationLimits;

import io.github.iy88.project2.account.kernel.AccountLifecycleViews.QuotaState;

import java.util.Set;
import java.util.UUID;

import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestAttribute;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

@RestController
@AccountLifecycleApi
@RequestMapping("/api/v1/admin/accounts")
@ApiAccess(minimum = AccessLevel.ADMIN)
public class AdminAccountLifecycleController {
    private static final Set<String> ACCOUNT_SORTS = Set.of("displayName", "createdAt", "accountId",
            "lastActivityAt", "sevenDayUsed", "fiveHourUsed");
    private static final Set<String> INVITATION_SORTS = Set.of("email", "createdAt", "expiresAt");
    private final AccountAdministration accounts;
    private final AccountEnrollment enrollment;
    private final AvatarUploads avatars;
    private final PaginationLimits paginationLimits;

    public AdminAccountLifecycleController(AccountAdministration accounts, AccountEnrollment enrollment,
            AvatarUploads avatars, PaginationLimits paginationLimits) {
        this.accounts = accounts;
        this.enrollment = enrollment;
        this.avatars = avatars;
        this.paginationLimits = paginationLimits;
    }

    @GetMapping
    ResultPage<AdminAccount> list(@RequestParam(required = false) String query,
            @RequestParam(required = false) String role,
            @RequestParam(required = false) String teacherQualificationStatus,
            @RequestParam(required = false) String accountStatus,
            @RequestParam(required = false) String quotaState,
            @RequestParam(required = false) Boolean hasActiveQuotaWindow,
            @RequestParam(required = false) Integer page,
            @RequestParam(required = false) Integer size, @RequestParam(required = false) String sort) {
        var roleFilter = AccountLifecycleRequests.filter(Role.class, role, "role");
        var qualification = AccountLifecycleRequests.filter(TeacherQualificationStatus.class,
                teacherQualificationStatus, "teacherQualificationStatus");
        var statusFilter = AccountLifecycleRequests.filter(AccountStatus.class, accountStatus, "accountStatus");
        var pagination = AccountLifecycleRequests.page(page, size, sort, ACCOUNT_SORTS, "createdAt,desc", paginationLimits);
        if (quotaState == null && hasActiveQuotaWindow == null) {
            return accounts.search(query, roleFilter, qualification, statusFilter, pagination);
        }
        return accounts.search(query, roleFilter, qualification, statusFilter,
                AccountLifecycleRequests.filter(QuotaState.class, quotaState, "quotaState"), hasActiveQuotaWindow, pagination);
    }

    @GetMapping("/{accountId}")
    AdminAccount detail(@PathVariable UUID accountId) {
        return accounts.get(accountId);
    }

    @GetMapping("/{accountId}/avatar")
    ReadUrl avatar(@PathVariable UUID accountId) {
        return avatars.readForAdministration(accountId);
    }

    @PostMapping("/teachers")
    @ResponseStatus(HttpStatus.ACCEPTED)
    TeacherInvitation invite(@RequestAttribute(ApiAccess.IDENTITY) Identity identity, @RequestBody Invite input) {
        return enrollment.inviteTeacher(identity.accountId(), input.email());
    }

    @GetMapping("/teachers")
    ResultPage<TeacherInvitation> teacherInvitations(
            @RequestParam(required = false) String invitationStatus,
            @RequestParam(required = false) Integer page,
            @RequestParam(required = false) Integer size,
            @RequestParam(required = false) String sort) {
        return accounts.teacherInvitations(AccountLifecycleRequests.filter(TeacherInvitationStatus.class,
                invitationStatus, "invitationStatus"),
                AccountLifecycleRequests.page(page, size, sort, INVITATION_SORTS, "createdAt,desc", paginationLimits));
    }

    @PostMapping("/teachers/{invitationId}/cancel")
    TeacherInvitation cancelTeacherInvitation(@RequestAttribute(ApiAccess.IDENTITY) Identity identity,
            @PathVariable UUID invitationId) {
        return accounts.cancelTeacherInvitation(identity.accountId(), invitationId);
    }

    @PostMapping("/{accountId}/disable")
    AdminAccount disable(@RequestAttribute(ApiAccess.IDENTITY) Identity identity, @PathVariable UUID accountId,
            @RequestBody StatusChange input) {
        return accounts.setStatus(identity.accountId(), accountId, AccountStatus.DISABLED, input.expectedRevision(),
                input.reason());
    }

    @PostMapping("/{accountId}/enable")
    AdminAccount enable(@RequestAttribute(ApiAccess.IDENTITY) Identity identity, @PathVariable UUID accountId,
            @RequestBody StatusChange input) {
        return accounts.setStatus(identity.accountId(), accountId, AccountStatus.ENABLED, input.expectedRevision(),
                input.reason());
    }

    record Invite(String email) {}

    record StatusChange(Long expectedRevision, String reason) {}
}
