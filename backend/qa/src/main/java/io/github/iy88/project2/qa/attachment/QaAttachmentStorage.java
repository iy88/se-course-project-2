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

    record ObjectMeta(long sizeBytes, String contentType, Instant lastModified, Instant expiresAt) {
        public ObjectMeta(long sizeBytes, String contentType, Instant lastModified) {
            this(sizeBytes, contentType, lastModified, null);
        }
    }

    record ObjectStat(long sizeBytes, String contentType, String checksum, byte[] header,
            Instant lastModified, byte[] content, Instant expiresAt) {
        public ObjectStat(long sizeBytes, String contentType, String checksum, byte[] header,
                Instant lastModified, byte[] content) {
            this(sizeBytes, contentType, checksum, header, lastModified, content, null);
        }

        public ObjectStat {
            header = header == null ? new byte[0] : header.clone();
            content = content == null ? new byte[0] : content.clone();
        }

        @Override
        public byte[] header() {
            return header.clone();
        }

        @Override
        public byte[] content() {
            return content.clone();
        }

        @Override
        public String toString() {
            return "ObjectStat[sizeBytes=" + sizeBytes + ", contentType=" + contentType + ", headerBytes="
                    + header.length + ", contentBytes=" + content.length + ", lastModified=" + lastModified
                    + "]";
        }
    }

    String allocateKey(UUID objectId);

    /** Allocates a server-side derived image key under the environment prefix. */
    String allocateDerivedKey(UUID objectId);

    /** Writes derived image bytes outside any business transaction. */
    void put(String objectKey, String mediaType, byte[] content) throws IOException;

    SignedUpload signPut(String objectKey, String mediaType, long sizeBytes, Instant expiresAt);

    String signGet(String objectKey, Instant expiresAt);

    /** Lightweight metadata probe; implementations must not download the object body. */
    Optional<ObjectMeta> probe(String objectKey) throws IOException;

    /** Bounded full validation read used once at confirmation; never reads more than maxBytes+1. */
    Optional<ObjectStat> inspect(String objectKey, long maxBytes) throws IOException;

    /** Returns empty only when the object is confirmed missing; other failures throw. */
    Optional<ObjectStat> stat(String objectKey) throws IOException;

    /** Reads the exact confirmed byte length; missing objects return empty. */
    Optional<byte[]> read(String objectKey, long sizeBytes) throws IOException;

    /** Deletes the object; a missing object is treated as already deleted. */
    void delete(String objectKey) throws IOException;
}
