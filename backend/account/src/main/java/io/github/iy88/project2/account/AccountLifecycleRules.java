package io.github.iy88.project2.account;

import java.util.Map;

final class AccountLifecycleRules {
    private AccountLifecycleRules() {}

    static String email(String raw) {
        if (raw == null) {
            throw AccountLifecycleFailure.input("email");
        }
        try {
            return AccountEmail.requireNormalized(raw);
        } catch (IllegalArgumentException invalid) {
            throw AccountLifecycleFailure.input("email");
        }
    }

    static String name(String raw) {
        return requiredText(raw, "displayName", 64);
    }

    static String requiredText(String raw, String field, int maxLength) {
        String value = raw == null ? "" : raw.strip();
        if (value.isBlank() || value.codePointCount(0, value.length()) > maxLength) {
            throw AccountLifecycleFailure.input(field);
        }
        return value;
    }

    static String encodePassword(String password) {
        int length = password == null ? 0 : password.codePointCount(0, password.length());
        if (length < 12 || length > 256) {
            throw AccountLifecycleFailure.input("password");
        }
        return AccountPasswordHash.encode(password.toCharArray());
    }

    static void requireCode(String code) {
        if (code == null || !code.matches("[0-9]{6}")) {
            throw AccountLifecycleFailure.input("verificationCode");
        }
    }

    static void requireRevision(Long expected, long current, Map<String, ?> details) {
        if (expected == null || expected < 1) {
            throw AccountLifecycleFailure.input("expectedRevision");
        }
        if (expected != current) {
            throw new AccountLifecycleFailure(409, "REVISION_CONFLICT", "Refresh and try again.", details);
        }
    }

    static void requireEnabled(AccountEntity account) {
        if (!account.enabled()) {
            throw new AccountLifecycleFailure(401, "AUTHENTICATION_REQUIRED", "Sign in to continue.");
        }
    }

    static AccountLifecycleFailure verificationInvalid() {
        return new AccountLifecycleFailure(422, "EMAIL_VERIFICATION_INVALID", "Check the verification code.");
    }

    static AccountLifecycleFailure invitationInvalid() {
        return new AccountLifecycleFailure(422, "EMAIL_VERIFICATION_INVALID", "Use a valid invitation link.");
    }

    static AccountLifecycleFailure conflict(String code, String message) {
        return new AccountLifecycleFailure(409, code, message);
    }
}
