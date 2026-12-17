package io.github.iy88.project2.http;

import io.github.iy88.project2.core.security.access.AccessLevel;
import io.github.iy88.project2.core.security.session.SessionAccess;

import jakarta.servlet.http.Cookie;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.net.URI;
import java.util.Arrays;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.core.annotation.AnnotatedElementUtils;
import org.springframework.http.HttpStatus;
import org.springframework.http.server.ServletServerHttpRequest;
import org.springframework.stereotype.Component;
import org.springframework.web.method.HandlerMethod;
import org.springframework.web.servlet.HandlerInterceptor;

@Component
public class ApiSecurity implements HandlerInterceptor {

    private static final Set<String> SAFE_METHODS = Set.of("GET", "HEAD", "OPTIONS", "TRACE");
    private final SessionAccess access;

    @Autowired
    public ApiSecurity(SessionAccess access) {
        this.access = Objects.requireNonNull(access, "SessionAccess is required");
    }

    /** Standalone test seam; production wiring uses the required constructor above. */
    public ApiSecurity(ObjectProvider<SessionAccess> access) {
        this.access = access == null ? null : access.getIfAvailable();
    }

    @Override
    public boolean preHandle(HttpServletRequest request, HttpServletResponse response, Object handler) {
        if (!(handler instanceof HandlerMethod method)) {
            return true;
        }
        ApiAccess policy = method.getMethodAnnotation(ApiAccess.class);
        if (policy == null) {
            policy = AnnotatedElementUtils.findMergedAnnotation(method.getBeanType(), ApiAccess.class);
        }
        boolean write = !SAFE_METHODS.contains(request.getMethod());
        ApiAccess.Mode mode = policy == null ? ApiAccess.Mode.SESSION : policy.value();
        switch (mode) {
            case PUBLIC_READ -> {
                if (write) {
                    throw csrfFailure();
                }
            }
            case ORIGIN_ONLY -> checkOrigin(request);
            case ENTRY -> {
                checkOrigin(request);
                String entry = cookie(request, SessionAccess.ENTRY_COOKIE);
                String csrf = header(request, "X-CSRF-Token");
                if (entry == null || csrf == null || !sessions().matchesEntryCsrf(entry, csrf)) {
                    throw csrfFailure();
                }
            }
            case SESSION -> checkSession(request, write, policy == null
                    ? AccessLevel.PENDING_TEACHER : policy.minimum());
        }
        return true;
    }

    public void checkSession(HttpServletRequest request, boolean write, AccessLevel minimum) {
        String token = cookie(request, SessionAccess.SESSION_COOKIE);
        if (token == null) {
            throw unauthenticated();
        }
        SessionAccess sessions = sessions();
        var identity = sessions.resolve(token).orElseThrow(ApiSecurity::unauthenticated);
        if (!identity.accessLevel().grants(minimum)) {
            throw new ApiFailure(HttpStatus.FORBIDDEN, "FORBIDDEN", "Permission denied.");
        }
        if (write) {
            checkOrigin(request);
            String csrf = header(request, "X-CSRF-Token");
            if (csrf == null || !sessions.matchesSessionCsrf(token, csrf)) {
                throw csrfFailure();
            }
        }
        request.setAttribute(ApiAccess.IDENTITY, identity);
    }

    private SessionAccess sessions() {
        if (access == null) {
            throw new IllegalStateException("SessionAccess is required");
        }
        return access;
    }

    public static void checkOrigin(HttpServletRequest request) {
        // The deployment gateway supplies the trusted external scheme, host and port.
        URI target = new ServletServerHttpRequest(request).getURI();
        String authority = target.getRawAuthority();
        int port = target.getPort();
        if (port == 443 && "https".equals(target.getScheme()) || port == 80 && "http".equals(target.getScheme())) {
            authority = authority.substring(0, authority.lastIndexOf(':'));
        }
        if (!(target.getScheme() + "://" + authority).equals(header(request, "Origin"))) {
            throw csrfFailure();
        }
    }

    public static String cookie(HttpServletRequest request, String name) {
        Cookie[] cookies = request.getCookies();
        if (cookies == null) {
            return null;
        }
        List<Cookie> matches = Arrays.stream(cookies).filter(cookie -> name.equals(cookie.getName())).toList();
        return matches.size() == 1 && !matches.getFirst().getValue().isBlank()
                ? matches.getFirst().getValue() : null;
    }

    public static String header(HttpServletRequest request, String name) {
        var values = request.getHeaders(name);
        if (!values.hasMoreElements()) {
            return null;
        }
        String value = values.nextElement();
        return values.hasMoreElements() || value.isBlank() || value.contains(",") ? null : value;
    }

    private static ApiFailure unauthenticated() {
        return new ApiFailure(HttpStatus.UNAUTHORIZED, "AUTHENTICATION_REQUIRED", "Sign in to continue.");
    }

    private static ApiFailure csrfFailure() {
        return new ApiFailure(HttpStatus.FORBIDDEN, "CSRF_INVALID", "Request could not be verified.");
    }
}
