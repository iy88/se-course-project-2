package io.github.iy88.project2.account.enrollment;

import io.github.iy88.project2.account.support.AccountLifecycleApi;

import io.github.iy88.project2.account.kernel.AccountLifecycleFailure;
import io.github.iy88.project2.account.kernel.AccountLifecycleViews.Summary;
import io.github.iy88.project2.account.kernel.AccountSessionIdentity.Role;
import io.github.iy88.project2.account.enrollment.AccountEnrollment.ActivationRequest;
import io.github.iy88.project2.account.enrollment.AccountEnrollment.CreationRequest;
import io.github.iy88.project2.account.enrollment.AccountEnrollment.EntryContext;
import io.github.iy88.project2.account.enrollment.AccountEnrollment.InvitationStatus;
import io.github.iy88.project2.account.enrollment.AccountEnrollment.ResendCooldown;
import io.github.iy88.project2.account.enrollment.AccountEnrollment;
import io.github.iy88.project2.account.support.AccountLifecycleRequests;
import io.github.iy88.project2.core.security.session.SessionAccess;
import io.github.iy88.project2.http.ApiAccess;

import jakarta.servlet.http.HttpServletRequest;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.CookieValue;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

@RestController
@AccountLifecycleApi
@RequestMapping("/api/v1")
@ApiAccess(ApiAccess.Mode.ENTRY)
public class AccountEnrollmentController {
    private final AccountEnrollment enrollment;

    public AccountEnrollmentController(AccountEnrollment enrollment) {
        this.enrollment = enrollment;
    }

    @PostMapping("/accounts")
    @ResponseStatus(HttpStatus.CREATED)
    Summary register(@RequestBody CreationRequest input, HttpServletRequest request,
            @CookieValue(SessionAccess.ENTRY_COOKIE) String entry, @RequestHeader("X-CSRF-Token") String csrf) {
        return enrollment.register(input, new EntryContext(entry, csrf, request.getRemoteAddr()));
    }

    @PostMapping("/account/invitations/status")
    InvitationStatus inspectInvitation(@RequestBody TokenInput input) {
        return enrollment.invitationStatus(input.token());
    }

    @PostMapping("/account/invitations/resend")
    @ResponseStatus(HttpStatus.ACCEPTED)
    ResendCooldown resendInvitation(@RequestBody ResendInput input, HttpServletRequest request,
            @CookieValue(SessionAccess.ENTRY_COOKIE) String entry, @RequestHeader("X-CSRF-Token") String csrf) {
        return enrollment.resendInvitation(input.token(), input.email(),
                new EntryContext(entry, csrf, request.getRemoteAddr()));
    }

    @PostMapping("/account/invitations/activate")
    @ResponseStatus(HttpStatus.CREATED)
    Summary activate(@RequestBody Activation input, HttpServletRequest request,
            @CookieValue(SessionAccess.ENTRY_COOKIE) String entry, @RequestHeader("X-CSRF-Token") String csrf) {
        Role role = AccountLifecycleRequests.filter(Role.class, input.inviteRole(), "inviteRole");
        if (role != Role.TEACHER && role != Role.ADMIN) {
            throw AccountLifecycleFailure.input("inviteRole");
        }
        var activation = new ActivationRequest(input.token(), role, input.displayName(), input.password());
        return enrollment.activate(activation, new EntryContext(entry, csrf, request.getRemoteAddr()));
    }

    record TokenInput(String token) { }
    record ResendInput(String token, String email) { }
    record Activation(String token, String inviteRole, String displayName, String password) {}
}
