package io.github.iy88.project2.account.kernel;

import java.util.Locale;

public final class AccountEmail {
    private AccountEmail() {}

    public static String normalize(String email) {
        return email.strip().toLowerCase(Locale.ROOT);
    }

    public static String requireNormalized(String email) {
        String normalized = normalize(email);
        if (normalized.length() > 254 || !normalized.matches("[^\\s@]+@[^\\s@]+\\.[^\\s@]+")) {
            throw new IllegalArgumentException("A valid email is required");
        }
        return normalized;
    }
}
