package io.github.iy88.project2.material.upload;

import java.io.IOException;
import java.time.Instant;
import java.util.Map;
import java.util.UUID;
import java.util.function.Consumer;

/**
 * Private material object storage. Signed URLs are created locally; candidates upload directly to
 * the provider. Object keys are allocated by the implementation so the deployment prefix never
 * leaks into the domain model.
 */
public interface MaterialObjectStorage {
    record SignedUpload(String url, Map<String, String> requiredHeaders) { }

    record ObjectStat(long sizeBytes, String contentType, String checksum) { }

    String allocateKey(UUID objectId);

    SignedUpload signPut(String objectKey, String mediaType, long sizeBytes, Instant expiresAt);

    String signGet(String objectKey, Instant expiresAt);

    String signDownload(String objectKey, String fileName, Instant expiresAt);

    ObjectStat stat(String objectKey) throws IOException;

    void read(String objectKey, long confirmedSize, Consumer<byte[]> consumer) throws IOException;

    /** Writes a server-side derived object; the key is unique and overwrite is forbidden. */
    void put(String objectKey, String mediaType, byte[] content) throws IOException;

    void delete(String objectKey) throws IOException;
}
