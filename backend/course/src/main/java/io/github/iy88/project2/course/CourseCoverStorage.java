package io.github.iy88.project2.course;

import java.io.IOException;
import java.time.Instant;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

/** Private object-storage port used by course cover authoring and public cover redirects. */
public interface CourseCoverStorage {
    String objectKey(UUID courseId, UUID uploadId, String mediaType);

    SignedUpload signUpload(String objectKey, String mediaType, long sizeBytes, Instant expiresAt)
            throws IOException;

    Optional<byte[]> readBounded(String objectKey, int maxBytes) throws IOException;

    String signRead(String objectKey, Instant expiresAt) throws IOException;

    record SignedUpload(String url, Map<String, String> headers) {
        public SignedUpload {
            headers = Map.copyOf(headers);
        }
    }
}
