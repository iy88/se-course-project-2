package io.github.iy88.project2.account.verification;

import io.github.iy88.project2.account.verification.AccountEmailCodes.Purpose;

import java.net.URI;
import java.util.Set;

public record AccountInvitationLinks(URI teacher, URI administrator) {
    private static final Set<String> LOOPBACK = Set.of("localhost", "127.0.0.1", "[::1]");

    public static AccountInvitationLinks configured(String teacher, String administrator) {
        return new AccountInvitationLinks(origin(teacher, "ACCOUNT_TEACHER_ACTIVATION_ORIGIN"),
                origin(administrator, "ACCOUNT_ADMIN_ACTIVATION_ORIGIN"));
    }

    public String url(Purpose purpose, String token) {
        if (!AccountVerificationCrypto.isInvitationToken(token)) {
            throw new IllegalArgumentException("Invalid invitation payload");
        }
        URI site = switch (purpose) {
            case INVITE_TEACHER -> teacher;
            case INVITE_ADMIN -> administrator;
            default -> throw new IllegalArgumentException("Invitation purpose required");
        };
        return site.resolve("/activate?token=" + token).toString();
    }

    private static URI origin(String value, String key) {
        try {
            URI uri = URI.create(value.trim());
            String host = uri.getHost();
            String path = uri.getRawPath();
            if (host != null && ("https".equalsIgnoreCase(uri.getScheme())
                    || "http".equalsIgnoreCase(uri.getScheme()) && LOOPBACK.contains(host))
                    && uri.getRawUserInfo() == null && uri.getRawQuery() == null
                    && uri.getRawFragment() == null && (path.isEmpty() || path.equals("/"))) {
                return uri;
            }
        } catch (IllegalArgumentException ignored) {
            // Quote the setting name only; connection configuration can contain sensitive values.
        }
        throw new IllegalArgumentException(key + " must be an HTTPS origin or an HTTP loopback origin");
    }
}
