package io.github.iy88.project2.statistics;

import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.LocalDate;
import java.util.Base64;
import java.util.UUID;
import java.util.regex.Pattern;

/** Opaque, bounded cursor for recent browsing pages; pins the initial asOf and the day position. */
final class RecentBrowsingCursor {
    static final int MAX_ENCODED_LENGTH = 512;
    private static final int MAX_DECODED_LENGTH = 256;
    private static final String VERSION = "v2";
    private static final Pattern TOKEN = Pattern.compile("[A-Za-z0-9_-]+");

    record Position(Instant maxAt, UUID id) { }

    record Parsed(Instant asOf, LocalDate day, Position after) { }

    private RecentBrowsingCursor() {
    }

    static String encode(Instant asOf, LocalDate day, Position after) {
        var raw = new StringBuilder(VERSION).append('|').append(asOf).append('|').append(day).append('|');
        if (after == null) {
            raw.append('-');
        } else {
            raw.append(after.id()).append('|').append(after.maxAt());
        }
        return Base64.getUrlEncoder().withoutPadding()
                .encodeToString(raw.toString().getBytes(StandardCharsets.UTF_8));
    }

    static Parsed decode(String cursor) {
        if (cursor == null || cursor.isBlank()) {
            return null;
        }
        if (cursor.length() > MAX_ENCODED_LENGTH || !TOKEN.matcher(cursor).matches()) {
            throw invalid();
        }
        byte[] decoded;
        try {
            decoded = Base64.getUrlDecoder().decode(cursor);
        } catch (IllegalArgumentException failure) {
            throw invalid();
        }
        if (decoded.length > MAX_DECODED_LENGTH) {
            throw invalid();
        }
        String[] parts = new String(decoded, StandardCharsets.US_ASCII).split("\\|", -1);
        try {
            if (parts.length == 4 && VERSION.equals(parts[0]) && "-".equals(parts[3])) {
                return new Parsed(Instant.parse(parts[1]), LocalDate.parse(parts[2]), null);
            }
            if (parts.length == 5 && VERSION.equals(parts[0])) {
                Position after = new Position(Instant.parse(parts[4]), UUID.fromString(parts[3]));
                return new Parsed(Instant.parse(parts[1]), LocalDate.parse(parts[2]), after);
            }
        } catch (RuntimeException failure) {
            throw invalid();
        }
        throw invalid();
    }

    private static IllegalArgumentException invalid() {
        return new IllegalArgumentException("Invalid cursor.");
    }
}
