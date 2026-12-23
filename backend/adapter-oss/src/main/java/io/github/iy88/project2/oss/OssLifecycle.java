package io.github.iy88.project2.oss;

import java.time.Instant;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.util.regex.Pattern;

/** Parses the provider's object-specific x-oss-expiration header without guessing bucket rules. */
public final class OssLifecycle {
    private static final Pattern EXPIRY = Pattern.compile("(?:^|,)\\s*expiry-date=\"([^\"]+)\"");

    private OssLifecycle() { }

    public static Instant expiration(String header) {
        if (header == null) {
            return null;
        }
        var match = EXPIRY.matcher(header);
        if (!match.find()) {
            return null;
        }
        try {
            return ZonedDateTime.parse(match.group(1), DateTimeFormatter.RFC_1123_DATE_TIME).toInstant();
        } catch (DateTimeParseException unavailable) {
            return null;
        }
    }
}
