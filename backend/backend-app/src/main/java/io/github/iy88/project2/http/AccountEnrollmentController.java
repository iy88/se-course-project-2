package io.github.iy88.project2.http;

import io.github.iy88.project2.account.AccountEmailCodes.Purpose;
import io.github.iy88.project2.account.AccountEnrollment;
import io.github.iy88.project2.account.AccountEnrollment.CreationRequest;
import io.github.iy88.project2.account.AccountEnrollment.EntryContext;
import io.github.iy88.project2.account.AccountLifecycleViews.Summary;
import io.github.iy88.project2.core.security.SessionAccess;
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
@RequestMapping("/api/v1")
@ApiAccess(ApiAccess.Mode.ENTRY)
class AccountEnrollmentController {
    private final AccountEnrollment enrollment;

    AccountEnrollmentController(AccountEnrollment enrollment) {
        this.enrollment = enrollment;
    }

    @PostMapping("/accounts")
    @ResponseStatus(HttpStatus.CREATED)
    Summary register(@RequestBody CreationRequest input, HttpServletRequest request,
            @CookieValue(SessionAccess.ENTRY_COOKIE) String entry, @RequestHeader("X-CSRF-Token") String csrf) {
        return enrollment.register(input, new EntryContext(entry, csrf, request.getRemoteAddr()));
    }

    @PostMapping("/account/invitations/activate")
    @ResponseStatus(HttpStatus.CREATED)
    Summary activate(@RequestBody Activation input, HttpServletRequest request,
            @CookieValue(SessionAccess.ENTRY_COOKIE) String entry, @RequestHeader("X-CSRF-Token") String csrf) {
        var purpose = AccountLifecycleRequests.filter(Purpose.class, input.purpose(), "purpose");
        var creation = new CreationRequest(input.email(), input.verificationCode(), input.displayName(), input.password());
        return enrollment.activate(creation, purpose, new EntryContext(entry, csrf, request.getRemoteAddr()));
    }

    record Activation(String email, String purpose, String verificationCode, String displayName, String password) {}
}
