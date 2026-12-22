package io.github.iy88.project2.qa.attachment;

import java.io.IOException;
import java.time.Instant;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

/**
 * Private QA attachment bucket. Object keys are allocated by the implementation; callers only see
 * opaque object identifiers and signed URLs.
 */
public interface QaAttachmentStorage {
    record SignedUpload(String url, Map<String, String> requiredHeaders) { }

    record ObjectStat(long sizeBytes, String contentType, String checksum, byte[] header) {
        public ObjectStat {
            header = header == null ? new byte[0] : header.clone();
        }

        @Override
        public byte[] header() {
            return header.clone();
        }

        @Override
        public String toString() {
            return "ObjectStat[sizeBytes=" + sizeBytes + ", contentType=" + contentType + ", headerBytes="
                    + header.length + "]";
        }
    }

    String allocateKey(UUID objectId);

    SignedUpload signPut(String objectKey, String mediaType, long sizeBytes, Instant expiresAt);

    String signGet(String objectKey, Instant expiresAt);

    /** Returns empty only when the object is confirmed missing; other failures throw. */
    Optional<ObjectStat> stat(String objectKey) throws IOException;

    /** Reads the exact confirmed byte length; missing objects return empty. */
    Optional<byte[]> read(String objectKey, long sizeBytes) throws IOException;

    /** Deletes the object; a missing object is treated as already deleted. */
    void delete(String objectKey) throws IOException;
}
