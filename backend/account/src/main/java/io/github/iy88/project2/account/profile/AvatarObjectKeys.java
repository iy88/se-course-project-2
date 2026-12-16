package io.github.iy88.project2.account.profile;

import java.util.Optional;
import java.util.UUID;

final class AvatarObjectKeys {
    private static final String STAGING_PREFIX = "account/avatar/staging/";
    private static final String PROCESSED_PREFIX = "account/avatar/processed/";
    private static final String PROCESSED_SUFFIX = ".png";

    private AvatarObjectKeys() {}

    static String staging(UUID uploadId) {
        return STAGING_PREFIX + uploadId;
    }

    static String processed(UUID uploadId) {
        return PROCESSED_PREFIX + uploadId + PROCESSED_SUFFIX;
    }

    static Optional<UUID> processedId(String objectKey) {
        if (objectKey == null || !objectKey.startsWith(PROCESSED_PREFIX)
                || !objectKey.endsWith(PROCESSED_SUFFIX)) {
            return Optional.empty();
        }
        String value = objectKey.substring(PROCESSED_PREFIX.length(),
                objectKey.length() - PROCESSED_SUFFIX.length());
        try {
            return Optional.of(UUID.fromString(value));
        } catch (IllegalArgumentException invalid) {
            return Optional.empty();
        }
    }

    static boolean valid(String objectKey) {
        return stagingId(objectKey).isPresent() || processedId(objectKey).isPresent();
    }

    private static Optional<UUID> stagingId(String objectKey) {
        if (objectKey == null || !objectKey.startsWith(STAGING_PREFIX)) {
            return Optional.empty();
        }
        try {
            return Optional.of(UUID.fromString(objectKey.substring(STAGING_PREFIX.length())));
        } catch (IllegalArgumentException invalid) {
            return Optional.empty();
        }
    }
}
