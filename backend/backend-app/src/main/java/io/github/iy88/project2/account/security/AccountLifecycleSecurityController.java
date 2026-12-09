package io.github.iy88.project2.account.security;

import io.github.iy88.project2.account.kernel.AccountEmail;
import io.github.iy88.project2.account.session.AccountSessionController;
import io.github.iy88.project2.account.session.AccountSessionService;
import io.github.iy88.project2.account.support.AccountSecurityFailures;
import io.github.iy88.project2.account.verification.AccountEmailCodes.Purpose;
import io.github.iy88.project2.account.verification.AccountVerificationStore;
import io.github.iy88.project2.core.security.access.AccessLevel;
import io.github.iy88.project2.core.security.session.SessionAccess;
import io.github.iy88.project2.http.ApiAccess;
import io.github.iy88.project2.http.ApiSecurity;

import com.fasterxml.jackson.annotation.JsonInclude;
import jakarta.servlet.http.HttpServletRequest;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import java.util.regex.Pattern;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import tools.jackson.databind.JsonNode;

@RestController
@RequestMapping("/api/v1/account")
public class AccountLifecycleSecurityController {
    private static final Pattern EMAIL = Pattern.compile("[^\\p{Z}\\p{Cntrl}@]+@[A-Za-z0-9.-]+");
    private static final String ADDRESS_DELIMITERS = ",;:<>()[\\]\"";
    private static final Pattern CODE = Pattern.compile("[0-9]{6}");
    private static final Pattern KEY = Pattern.compile("[A-Za-z0-9._:-]{1,128}");
    private final AccountLifecycleSecurity security;
    private final AccountSessionService sessions;
    private final ApiSecurity access;

    public AccountLifecycleSecurityController(AccountLifecycleSecurity security, AccountSessionService sessions,
            ApiSecurity access) {
        this.security = security;
        this.sessions = sessions;
        this.access = access;
    }

    @PutMapping("/password")
    @ApiAccess
    ResponseEntity<Void> changePassword(@RequestBody PasswordChange body, HttpServletRequest request) {
        validatePassword(body.currentPassword(), "currentPassword");
        validatePassword(body.newPassword(), "newPassword");
        security.changePassword(actor(request), body.currentPassword(), body.newPassword());
        return clearSession(ResponseEntity.status(HttpStatus.NO_CONTENT)).build();
    }

    @PostMapping("/email-verifications")
    @ApiAccess(ApiAccess.Mode.ORIGIN_ONLY)
    ResponseEntity<?> requestVerification(@RequestBody VerificationInput body, HttpServletRequest request) {
        Purpose purpose = parsePurpose(body.purpose());
        if (purpose == Purpose.INVITE_TEACHER || purpose == Purpose.INVITE_ADMIN) {
            throw AccountSecurityFailures.input("purpose");
        }
        if (purpose == Purpose.EMAIL_CHANGE) {
            access.checkSession(request, true, AccessLevel.PENDING_TEACHER);
            var result = security.requestEmailChange(actor(request), validateEmail(body.email(), "email"),
                    request.getRemoteAddr(), idempotencyKey(request));
            validateResult(result);
            long cooldown = security.resendAfterSeconds(purpose);
            return ResponseEntity.accepted().body(new Issued(purpose, List.of(
                    new Reference(result.first(), "OLD", result.expiresAt()),
                    new Reference(result.second(), "NEW", result.expiresAt())),
                    result.retryAfter() == null ? cooldown : result.retryAfter(),
                    result.retryAfter() != null));
        }

        String nonce = nonce(request);
        var result = security.requestEntry(validateEmail(body.email(), "email"), purpose, nonce,
                request.getRemoteAddr(), purpose == Purpose.PASSWORD_RESET ? idempotencyKey(request) : null);
        validateResult(result);
        long cooldown = security.resendAfterSeconds(purpose);
        if (purpose == Purpose.PASSWORD_RESET) {
            return ResponseEntity.accepted().body(new Issued(purpose,
                    List.of(new Reference(result.first(), null, result.expiresAt())),
                    cooldown, false));
        }
        return ResponseEntity.accepted().body(new Cooldown(cooldown));
    }

    @PostMapping("/password-resets")
    @ApiAccess(ApiAccess.Mode.ENTRY)
    ResponseEntity<Void> resetPassword(@RequestBody PasswordReset body, HttpServletRequest request) {
        validateCode(body.code(), "code");
        validatePassword(body.newPassword(), "newPassword");
        boolean hasId = hasReference(body.verificationId());
        boolean hasEmail = hasReference(body.email());
        if (hasId == hasEmail) {
            throw AccountSecurityFailures.input("verificationId");
        }
        String email = hasEmail ? validateEmail(referenceText(body.email(), "email"), "email") : null;
        UUID reference = hasId ? uuid(referenceText(body.verificationId(), "verificationId"), "verificationId") : null;
        String entry = nonce(request);
        String ip = request.getRemoteAddr();
        String key = idempotencyKey(request);
        validateResult(email == null ? security.reset(entry, ip, key, reference, body.code(), body.newPassword())
                : security.reset(entry, ip, key, reference, email, body.code(), body.newPassword()));
        return clearSession(ResponseEntity.status(HttpStatus.NO_CONTENT)).build();
    }

    @PutMapping("/email")
    @ApiAccess
    ResponseEntity<ChangedEmail> changeEmail(@RequestBody EmailChange body, HttpServletRequest request) {
        validateCode(body.oldCode(), "oldCode");
        validateCode(body.newCode(), "newCode");
        String email = validateEmail(body.newEmail(), "newEmail");
        var actor = actor(request);
        validateResult(security.changeEmail(actor, email, idempotencyKey(request),
                body.oldVerificationId() == null ? null : uuid(body.oldVerificationId(), "oldVerificationId"), body.oldCode(),
                body.newVerificationId() == null ? null : uuid(body.newVerificationId(), "newVerificationId"), body.newCode()));
        return clearSession(ResponseEntity.ok()).body(new ChangedEmail(actor.accountId(), email));
    }

    private static boolean hasReference(JsonNode value) {
        return value != null && !value.isMissingNode();
    }

    private static String referenceText(JsonNode value, String field) {
        if (!value.isString()) {
            throw AccountSecurityFailures.input(field);
        }
        return value.asString();
    }

    private AccountSessionService.Actor actor(HttpServletRequest request) {
        return sessions.securityActor(ApiSecurity.cookie(request, SessionAccess.SESSION_COOKIE));
    }

    private String nonce(HttpServletRequest request) {
        return security.entryNonce(ApiSecurity.cookie(request, SessionAccess.ENTRY_COOKIE),
                ApiSecurity.header(request, "X-CSRF-Token"));
    }

    private static ResponseEntity.BodyBuilder clearSession(ResponseEntity.BodyBuilder response) {
        return response.header(HttpHeaders.SET_COOKIE,
                AccountSessionController.cookie(SessionAccess.SESSION_COOKIE, "", true, Duration.ZERO),
                AccountSessionController.cookie(SessionAccess.CSRF_COOKIE, "", false, Duration.ZERO));
    }

    private static void validateResult(AccountVerificationStore.Outcome result) {
        if (result.error() != null) {
            throw AccountSecurityFailures.result(result.error());
        }
    }

    private static String idempotencyKey(HttpServletRequest request) {
        String key = ApiSecurity.header(request, "Idempotency-Key");
        if (key == null || !KEY.matcher(key).matches()) {
            throw AccountSecurityFailures.input("Idempotency-Key");
        }
        return key;
    }

    private static Purpose parsePurpose(String purpose) {
        try {
            return Purpose.valueOf(purpose == null ? "" : purpose);
        } catch (IllegalArgumentException failure) {
            throw AccountSecurityFailures.input("purpose");
        }
    }

    private static UUID uuid(String value, String field) {
        try {
            if (value == null || value.length() != 36) {
                throw new IllegalArgumentException("UUID is required");
            }
            return UUID.fromString(value);
        } catch (IllegalArgumentException failure) {
            throw AccountSecurityFailures.input(field);
        }
    }

    private static String validateEmail(String email, String field) {
        if (email == null || email.length() > 254 || !EMAIL.matcher(email.strip()).matches()
                || email.chars().anyMatch(character -> ADDRESS_DELIMITERS.indexOf(character) >= 0)) {
            throw AccountSecurityFailures.input(field);
        }
        return AccountEmail.normalize(email);
    }

    private static void validatePassword(String password, String field) {
        int length = password == null ? 0 : password.codePointCount(0, password.length());
        if (length < 12 || length > 256) {
            throw AccountSecurityFailures.input(field);
        }
    }

    private static void validateCode(String code, String field) {
        if (code == null || !CODE.matcher(code).matches()) {
            throw AccountSecurityFailures.input(field);
        }
    }

    record PasswordChange(String currentPassword, String newPassword) {
        @Override
        public String toString() {
            return "PasswordChange[redacted]";
        }
    }

    record PasswordReset(JsonNode verificationId, JsonNode email, String code, String newPassword) {
        @Override
        public String toString() {
            return "PasswordReset[redacted]";
        }
    }

    record EmailChange(String newEmail, String oldVerificationId, String oldCode, String newVerificationId,
            String newCode) {
        @Override
        public String toString() {
            return "EmailChange[redacted]";
        }
    }

    record VerificationInput(String email, String purpose) {
        @Override
        public String toString() {
            return "VerificationInput[redacted]";
        }
    }

    @JsonInclude(JsonInclude.Include.NON_NULL)
    record Reference(UUID verificationId, String side, Instant expiresAt) { }
    record Issued(Purpose purpose, List<Reference> requests, long resendAfterSeconds, boolean reused) { }
    record Cooldown(long resendAfterSeconds) { }
    record ChangedEmail(UUID accountId, String email) { }
}
