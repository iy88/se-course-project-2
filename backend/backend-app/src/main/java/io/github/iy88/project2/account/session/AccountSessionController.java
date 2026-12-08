package io.github.iy88.project2.account.session;

import io.github.iy88.project2.core.security.session.SessionAccess;
import io.github.iy88.project2.http.ApiAccess;
import io.github.iy88.project2.http.ApiFailure;
import io.github.iy88.project2.http.ApiSecurity;

import jakarta.servlet.http.HttpServletRequest;
import java.time.Duration;
import java.time.Instant;
import java.util.Map;
import java.util.regex.Pattern;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseCookie;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1/account")
public class AccountSessionController {
    private static final int PASSWORD_MIN = 12;
    private static final int PASSWORD_MAX = 256;
    private static final Pattern EMAIL = Pattern.compile("[^\\p{Space}\\p{Cntrl}@]+@[^\\p{Space}\\p{Cntrl}@]+",
            Pattern.UNICODE_CHARACTER_CLASS);
    private final AccountSessionService sessions;

    public AccountSessionController(AccountSessionService sessions) {
        this.sessions = sessions;
    }

    @GetMapping("/entry-context")
    @ApiAccess(ApiAccess.Mode.PUBLIC_READ)
    ResponseEntity<EntryView> entry(HttpServletRequest request) {
        var entry = sessions.entry(request.getRemoteAddr(), ApiSecurity.cookie(request, SessionAccess.ENTRY_COOKIE));
        return ResponseEntity.ok().header(HttpHeaders.CACHE_CONTROL, "no-store").header(HttpHeaders.SET_COOKIE,
                cookie(SessionAccess.ENTRY_COOKIE, entry.cookie(), true, Duration.ofMinutes(30)))
                .body(new EntryView(entry.csrf(), entry.expiresAt(), new Limits(PASSWORD_MIN, PASSWORD_MAX, 64)));
    }

    @PostMapping("/session")
    @ApiAccess(ApiAccess.Mode.ENTRY)
    ResponseEntity<AccountSessionService.IdentityView> signIn(@RequestBody LoginInput body,
            HttpServletRequest request) {
        validate(body);
        var login = sessions.signIn(body.email(), body.password(), request.getRemoteAddr(),
                ApiSecurity.cookie(request, SessionAccess.ENTRY_COOKIE), ApiSecurity.header(request, "X-CSRF-Token"));
        var expiry = login.identity().session();
        Duration lifetime = Duration.between(expiry.issuedAt(), expiry.absoluteExpiresAt());
        return ResponseEntity.ok().header(HttpHeaders.SET_COOKIE,
                cookie(SessionAccess.SESSION_COOKIE, login.credentials().token(), true, lifetime),
                cookie(SessionAccess.CSRF_COOKIE, login.credentials().csrf(), false, lifetime),
                cookie(SessionAccess.ENTRY_COOKIE, "", true, Duration.ZERO)).body(login.identity());
    }

    @GetMapping("/session")
    @ApiAccess(ApiAccess.Mode.PUBLIC_READ)
    AccountSessionService.IdentityView current(HttpServletRequest request) {
        return sessions.current(ApiSecurity.cookie(request, SessionAccess.SESSION_COOKIE)).orElseThrow(() ->
                new ApiFailure(HttpStatus.UNAUTHORIZED, "AUTHENTICATION_REQUIRED", "Sign in to continue."));
    }

    @DeleteMapping("/session")
    @ApiAccess(ApiAccess.Mode.ORIGIN_ONLY)
    ResponseEntity<Void> signOut(HttpServletRequest request) {
        sessions.signOut(ApiSecurity.cookie(request, SessionAccess.SESSION_COOKIE));
        return ResponseEntity.noContent().header(HttpHeaders.SET_COOKIE,
                cookie(SessionAccess.SESSION_COOKIE, "", true, Duration.ZERO),
                cookie(SessionAccess.CSRF_COOKIE, "", false, Duration.ZERO)).build();
    }

    private static void validate(LoginInput body) {
        var fields = new java.util.LinkedHashMap<String, String>();
        String email = body.email();
        if (email == null || email.length() > 254 || !EMAIL.matcher(email.strip()).matches()) {
            fields.put("email", "A valid email is required.");
        }
        String password = body.password();
        int length = password == null ? 0 : password.codePointCount(0, password.length());
        if (length < PASSWORD_MIN || length > PASSWORD_MAX) {
            fields.put("password", "The password length is invalid.");
        }
        if (!fields.isEmpty()) {
            throw new ApiFailure(HttpStatus.UNPROCESSABLE_ENTITY, "INPUT_INVALID", "Invalid input.",
                    Map.of("fields", fields));
        }
    }

    public static String cookie(String name, String value, boolean httpOnly, Duration duration) {
        return ResponseCookie.from(name, value).httpOnly(httpOnly).secure(true).path("/").sameSite("Lax")
                .maxAge(duration).build().toString();
    }

    record LoginInput(String email, String password) {
        @Override
        public String toString() {
            return "LoginInput[redacted]";
        }
    }

    record EntryView(String csrfToken, Instant expiresAt, Limits limits) { }

    record Limits(int passwordMinLength, int passwordMaxLength, int displayNameMaxLength) { }
}
