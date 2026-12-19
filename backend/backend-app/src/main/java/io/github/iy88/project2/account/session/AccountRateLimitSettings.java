package io.github.iy88.project2.account.session;

import java.time.Duration;
import java.util.EnumMap;
import java.util.Map;

import org.springframework.core.env.PropertyResolver;

/** Per-dimension account rate limits loaded from the application environment. */
public record AccountRateLimitSettings(Map<Bucket, Rule> rules) {
    public AccountRateLimitSettings {
        var copy = new EnumMap<Bucket, Rule>(Bucket.class);
        copy.putAll(rules);
        for (var bucket : Bucket.values()) {
            if (!copy.containsKey(bucket)) {
                throw new IllegalArgumentException("Missing account rate limit for " + bucket);
            }
        }
        rules = Map.copyOf(copy);
    }

    public static AccountRateLimitSettings from(PropertyResolver environment) {
        var values = new EnumMap<Bucket, Rule>(Bucket.class);
        for (var bucket : Bucket.values()) {
            int maximum = integer(environment, bucket.prefix + "_LIMIT");
            String window = required(environment, bucket.prefix + "_WINDOW");
            try {
                values.put(bucket, new Rule(maximum, duration(bucket.prefix + "_WINDOW", window)));
            } catch (IllegalArgumentException invalid) {
                throw new IllegalArgumentException(bucket.prefix + ": " + invalid.getMessage(), invalid);
            }
        }
        return new AccountRateLimitSettings(values);
    }


    public Rule rule(Bucket bucket) {
        return rules.get(bucket);
    }

    public long seconds(Bucket bucket) {
        return Math.max(1, Math.ceilDiv(rule(bucket).window().toMillis(), 1000));
    }

    private static String required(PropertyResolver environment, String key) {
        String configured = environment.getProperty(key);
        if (configured == null || configured.isBlank()) {
            throw new IllegalArgumentException(key + " must be configured");
        }
        return configured;
    }

    private static int integer(PropertyResolver environment, String key) {
        try {
            return Integer.parseInt(required(environment, key));
        } catch (NumberFormatException invalid) {
            throw new IllegalArgumentException(key + " must be an integer", invalid);
        }
    }

    private static Duration duration(String key, String value) {
        try {
            return Duration.parse(value);
        } catch (RuntimeException invalid) {
            throw new IllegalArgumentException(key + " must be an ISO-8601 duration greater than zero", invalid);
        }
    }

    public enum Bucket {
        ENTRY_IP("ACCOUNT_ENTRY_IP"),
        ENTRY_NONCE("ACCOUNT_ENTRY_NONCE"),
        ENTRY_EMAIL("ACCOUNT_ENTRY_EMAIL"),
        LOGIN_IP("ACCOUNT_LOGIN_IP"),
        LOGIN_EMAIL("ACCOUNT_LOGIN_EMAIL"),
        LOGIN_ENTRY("ACCOUNT_LOGIN_ENTRY"),
        INVITATION_IP("ACCOUNT_INVITATION_IP"),
        INVITATION_NONCE("ACCOUNT_INVITATION_NONCE"),
        INVITATION_EMAIL("ACCOUNT_INVITATION_EMAIL"),
        EMAIL_SEND_PURPOSE("ACCOUNT_EMAIL_SEND_PURPOSE"),
        EMAIL_SEND_IP("ACCOUNT_EMAIL_SEND_IP"),
        EMAIL_SEND_ENTRY("ACCOUNT_EMAIL_SEND_ENTRY"),
        EMAIL_SEND_COOLDOWN("ACCOUNT_EMAIL_SEND_COOLDOWN"),
        EMAIL_CHANGE_IP("ACCOUNT_EMAIL_CHANGE_IP"),
        EMAIL_CHANGE_OWNER("ACCOUNT_EMAIL_CHANGE_OWNER"),
        EMAIL_CHANGE_ADDRESS("ACCOUNT_EMAIL_CHANGE_ADDRESS"),
        EMAIL_CHANGE_COOLDOWN("ACCOUNT_EMAIL_CHANGE_COOLDOWN"),
        EMAIL_CHANGE_SUBMIT("ACCOUNT_EMAIL_CHANGE_SUBMIT"),
        RESET_IP("ACCOUNT_RESET_IP"),
        RESET_NONCE("ACCOUNT_RESET_NONCE"),
        RESET_EMAIL("ACCOUNT_RESET_EMAIL");

        private final String prefix;

        Bucket(String prefix) {
            this.prefix = prefix;
        }
    }

    public record Rule(int maximum, Duration window) {
        public Rule {
            if (maximum < 1 || maximum > 1_000_000) {
                throw new IllegalArgumentException("Account rate limit maximum must be from 1 to 1000000");
            }
            if (window == null || window.compareTo(Duration.ofMillis(1)) < 0
                    || window.getNano() % 1_000_000 != 0
                    || window.compareTo(Duration.ofMillis(Long.MAX_VALUE)) > 0) {
                throw new IllegalArgumentException("Account rate limit window must be a positive whole number of "
                        + "milliseconds representable as a long");
            }
        }
    }
}
