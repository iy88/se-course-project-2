package io.github.iy88.project2.http;

import java.util.Set;
import java.util.UUID;

import io.github.iy88.project2.account.AccountAdministration;
import io.github.iy88.project2.account.AccountEnrollment;
import io.github.iy88.project2.account.AccountLifecycleViews.AdminAccount;
import io.github.iy88.project2.account.AccountLifecycleViews.Invitation;
import io.github.iy88.project2.account.AccountLifecycleViews.ResultPage;
import io.github.iy88.project2.account.AccountSessionIdentity.AccountStatus;
import io.github.iy88.project2.account.AccountSessionIdentity.Role;
import io.github.iy88.project2.account.AccountSessionIdentity.TeacherQualificationStatus;
import io.github.iy88.project2.core.security.AccessLevel;
import io.github.iy88.project2.core.security.SessionAccess.Identity;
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
@RequestMapping("/api/v1/admin/accounts")
@ApiAccess(minimum = AccessLevel.ADMIN)
class AdminAccountLifecycleController {
    private static final Set<String> SORTS = Set.of("displayName", "createdAt", "accountId");
    private final AccountAdministration accounts;
    private final AccountEnrollment enrollment;

    AdminAccountLifecycleController(AccountAdministration accounts, AccountEnrollment enrollment) {
        this.accounts = accounts;
        this.enrollment = enrollment;
    }

    @GetMapping
    ResultPage<AdminAccount> list(@RequestParam(required = false) String query,
            @RequestParam(required = false) String role,
            @RequestParam(required = false) String teacherQualificationStatus,
            @RequestParam(required = false) String accountStatus, @RequestParam(required = false) Integer page,
            @RequestParam(required = false) Integer size, @RequestParam(required = false) String sort) {
        return accounts.search(query, AccountLifecycleRequests.filter(Role.class, role, "role"),
                AccountLifecycleRequests.filter(TeacherQualificationStatus.class, teacherQualificationStatus,
                        "teacherQualificationStatus"),
                AccountLifecycleRequests.filter(AccountStatus.class, accountStatus, "accountStatus"),
                AccountLifecycleRequests.page(page, size, sort, SORTS, "createdAt,desc"));
    }

    @GetMapping("/{accountId}")
    AdminAccount detail(@PathVariable UUID accountId) {
        return accounts.get(accountId);
    }

    @PostMapping("/teachers")
    @ResponseStatus(HttpStatus.ACCEPTED)
    Invitation invite(@RequestAttribute(ApiAccess.IDENTITY) Identity identity, @RequestBody Invite input) {
        return enrollment.inviteTeacher(identity.accountId(), input.email());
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
