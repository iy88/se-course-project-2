package io.github.iy88.project2.account.teacher;

import io.github.iy88.project2.account.support.AccountLifecycleApi;

import io.github.iy88.project2.account.kernel.AccountLifecycleViews.AdminApplication;
import io.github.iy88.project2.account.kernel.AccountLifecycleViews.ApplicationStatus;
import io.github.iy88.project2.account.kernel.AccountLifecycleViews.Decision;
import io.github.iy88.project2.account.kernel.AccountLifecycleViews.MyApplication;
import io.github.iy88.project2.account.kernel.AccountLifecycleViews.ResultPage;
import io.github.iy88.project2.account.support.AccountLifecycleRequests;
import io.github.iy88.project2.account.teacher.TeacherApplications;
import io.github.iy88.project2.core.security.access.AccessLevel;
import io.github.iy88.project2.core.security.session.SessionAccess.Identity;
import io.github.iy88.project2.http.ApiAccess;
import io.github.iy88.project2.http.PaginationLimits;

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
@RequestMapping("/api/v1")
public class TeacherApplicationController {
    private static final String MY = "/account/teacher-applications";
    private static final String ADMIN = "/admin/teacher-applications";
    private static final Set<String> SORTS = Set.of("submittedAt");
    private final TeacherApplications applications;
    private final PaginationLimits paginationLimits;

    public TeacherApplicationController(TeacherApplications applications, PaginationLimits paginationLimits) {
        this.applications = applications;
        this.paginationLimits = paginationLimits;
    }

    @PostMapping(MY)
    @ResponseStatus(HttpStatus.CREATED)
    MyApplication submit(@RequestAttribute(ApiAccess.IDENTITY) Identity identity, @RequestBody Application input) {
        return applications.submit(identity.accountId(), input.statement());
    }

    @GetMapping(MY)
    ResultPage<MyApplication> mine(@RequestAttribute(ApiAccess.IDENTITY) Identity identity,
            @RequestParam(required = false) Integer page, @RequestParam(required = false) Integer size,
            @RequestParam(required = false) String sort) {
        return applications.mine(identity.accountId(), AccountLifecycleRequests.page(page, size, sort, SORTS,
                "submittedAt,desc", paginationLimits));
    }

    @GetMapping(ADMIN)
    @ApiAccess(minimum = AccessLevel.ADMIN)
    ResultPage<AdminApplication> list(@RequestParam(required = false) String applicationStatus,
            @RequestParam(required = false) Integer page, @RequestParam(required = false) Integer size,
            @RequestParam(required = false) String sort) {
        return applications.queue(AccountLifecycleRequests.filter(ApplicationStatus.class, applicationStatus,
                "applicationStatus"), AccountLifecycleRequests.page(page, size, sort, SORTS, "submittedAt,desc", paginationLimits));
    }

    @GetMapping(ADMIN + "/{applicationId}")
    @ApiAccess(minimum = AccessLevel.ADMIN)
    AdminApplication detail(@PathVariable UUID applicationId) {
        return applications.detail(applicationId);
    }

    @PostMapping(ADMIN + "/{applicationId}/approve")
    @ApiAccess(minimum = AccessLevel.ADMIN)
    Decision approve(@RequestAttribute(ApiAccess.IDENTITY) Identity identity, @PathVariable UUID applicationId,
            @RequestBody Approval input) {
        return applications.decide(identity.accountId(), applicationId, input.expectedRevision(), null, true);
    }

    @PostMapping(ADMIN + "/{applicationId}/reject")
    @ApiAccess(minimum = AccessLevel.ADMIN)
    Decision reject(@RequestAttribute(ApiAccess.IDENTITY) Identity identity, @PathVariable UUID applicationId,
            @RequestBody Rejection input) {
        return applications.decide(identity.accountId(), applicationId, input.expectedRevision(), input.reason(), false);
    }

    record Application(String statement) {}

    record Approval(Long expectedRevision) {}

    record Rejection(Long expectedRevision, String reason) {}
}
