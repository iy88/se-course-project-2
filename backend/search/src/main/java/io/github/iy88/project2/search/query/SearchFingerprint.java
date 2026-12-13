package io.github.iy88.project2.search.query;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.List;
import java.util.Objects;
import java.util.UUID;
import java.util.stream.Collectors;

/**
 * Canonical fingerprint of one keyword search scope. Every field is length-delimited so different
 * query, filter or audience combinations cannot collide; paging, the caller, the model generation
 * and the index revision are not part of it. A new index version must therefore be detected from
 * the published snapshot instead of becoming a different cache key.
 */
final class SearchFingerprint {
    static final String RANKING_VERSION = "course-search-snapshot-v2";
    private static final String SHA_256 = "SHA-256";

    private SearchFingerprint() {
    }

    /** Strips the query and folds runs of whitespace into one space without changing case. */
    static String normalizeKeyword(String keyword) {
        if (keyword == null) {
            return "";
        }
        return keyword.strip().replaceAll("(?U)\\s+", " ");
    }

    /** Removes duplicate and null tags and orders the remainder, so tag order is not a cache key. */
    static List<UUID> normalizeTags(List<UUID> tags) {
        if (tags == null) {
            return List.of();
        }
        return tags.stream().filter(Objects::nonNull).distinct().sorted().toList();
    }

    static String of(UUID categoryId, List<UUID> tags, String keyword, boolean authenticated) {
        StringBuilder canonical = new StringBuilder(160);
        append(canonical, "category", categoryId == null ? "" : categoryId.toString());
        append(canonical, "tags",
                normalizeTags(tags).stream().map(UUID::toString).collect(Collectors.joining(",")));
        append(canonical, "keyword", normalizeKeyword(keyword));
        append(canonical, "scope", authenticated ? "session" : "public");
        append(canonical, "ranking", RANKING_VERSION);
        return HexFormat.of().formatHex(digest(canonical.toString()));
    }

    private static void append(StringBuilder target, String name, String value) {
        target.append(name).append('=').append(value.getBytes(StandardCharsets.UTF_8).length)
                .append(':').append(value).append('\n');
    }

    private static byte[] digest(String value) {
        try {
            return MessageDigest.getInstance(SHA_256).digest(value.getBytes(StandardCharsets.UTF_8));
        } catch (NoSuchAlgorithmException failure) {
            throw new IllegalStateException("SHA-256 is required", failure);
        }
    }
}
