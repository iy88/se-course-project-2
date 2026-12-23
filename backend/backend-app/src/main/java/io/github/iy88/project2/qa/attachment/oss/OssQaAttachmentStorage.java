package io.github.iy88.project2.qa.attachment.oss;

import com.aliyun.sdk.service.oss2.OSSClient;
import com.aliyun.sdk.service.oss2.PresignOptions;
import com.aliyun.sdk.service.oss2.exceptions.ServiceException;
import com.aliyun.sdk.service.oss2.models.DeleteObjectRequest;
import com.aliyun.sdk.service.oss2.models.GetObjectRequest;
import com.aliyun.sdk.service.oss2.models.HeadObjectRequest;
import com.aliyun.sdk.service.oss2.models.PutObjectRequest;
import io.github.iy88.project2.oss.OssConnection;
import io.github.iy88.project2.qa.attachment.QaAttachmentFailure;
import io.github.iy88.project2.qa.attachment.QaAttachmentStorage;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.core.env.Environment;

/**
 * Aliyun OSS implementation of the private QA attachment bucket. Configuration is resolved on
 * first use so non-storage test contexts can start without QA bucket credentials.
 */
public final class OssQaAttachmentStorage implements QaAttachmentStorage, AutoCloseable {
    private static final Logger LOG = LoggerFactory.getLogger(OssQaAttachmentStorage.class);
    private static final int HEADER_BYTES = 64;
    private static final long STAT_READ_MAX_BYTES = 64L * 1024 * 1024;

    private final Environment environment;
    private OSSClient client;
    private OSSClient signer;
    private String bucket;
    private String prefix;

    public OssQaAttachmentStorage(Environment environment) {
        this.environment = environment;
    }

    OssQaAttachmentStorage(Environment environment, OSSClient client, OSSClient signer, String bucket,
            String prefix) {
        this.environment = environment;
        this.client = client;
        this.signer = signer;
        this.bucket = bucket;
        this.prefix = prefix;
    }

    @Override
    public String allocateKey(UUID objectId) {
        ensureConfigured();
        return prefix + "/qa/attachment/original/" + objectId;
    }

    @Override
    public String allocateDerivedKey(UUID objectId) {
        ensureConfigured();
        return prefix + "/qa/attachment/derived/" + objectId;
    }

    @Override
    public void put(String objectKey, String mediaType, byte[] content) throws IOException {
        ensureConfigured();
        if (objectKey == null || content == null || content.length == 0) {
            throw new IOException("QA derived object content must not be empty.");
        }
        try {
            client.putObject(PutObjectRequest.newBuilder().bucket(bucket).key(objectKey)
                    .contentType(mediaType).forbidOverwrite(true)
                    .body(com.aliyun.sdk.service.oss2.transport.BinaryData.fromBytes(content)).build());
        } catch (RuntimeException failure) {
            throw new IOException("QA derived object write failed (" + failureClasses(failure) + ").", failure);
        }
    }

    @Override
    public SignedUpload signPut(String objectKey, String mediaType, long sizeBytes, Instant expiresAt) {
        ensureConfigured();
        try {
            var request = PutObjectRequest.newBuilder().bucket(bucket).key(objectKey).contentType(mediaType)
                    .contentLength(Math.toIntExact(sizeBytes))
                    .header("Content-Length", Long.toString(sizeBytes)).forbidOverwrite(true).build();
            var signed = signer.presign(request, PresignOptions.newBuilder().expiration(expiresAt).build());
            Map<String, String> headers = new LinkedHashMap<>();
            signed.signedHeaders().orElse(Map.of()).forEach((name, value) -> {
                if (!name.equalsIgnoreCase("host") && !name.equalsIgnoreCase("content-length")) {
                    headers.put(name, value);
                }
            });
            headers.putIfAbsent("Content-Type", mediaType);
            headers.putIfAbsent("x-oss-forbid-overwrite", "true");
            return new SignedUpload(signed.url(), Map.copyOf(headers));
        } catch (RuntimeException unavailable) {
            throw QaAttachmentFailure.storageUnavailable();
        }
    }

    @Override
    public String signGet(String objectKey, Instant expiresAt) {
        ensureConfigured();
        try {
            var request = GetObjectRequest.newBuilder().bucket(bucket).key(objectKey).build();
            return signer.presign(request, PresignOptions.newBuilder().expiration(expiresAt).build()).url();
        } catch (RuntimeException unavailable) {
            throw QaAttachmentFailure.storageUnavailable();
        }
    }

    @Override
    public Optional<ObjectMeta> probe(String objectKey) throws IOException {
        ensureConfigured();
        try {
            var head = client.headObject(HeadObjectRequest.newBuilder().bucket(bucket).key(objectKey).build());
            Long length = head.contentLength();
            if (length == null || length < 0) {
                throw new IOException("QA attachment storage metadata is incomplete.");
            }
            return Optional.of(new ObjectMeta(length, head.contentType(), toInstant(head.lastModified())));
        } catch (IOException incomplete) {
            throw incomplete;
        } catch (ServiceException failure) {
            if (isMissing(failure)) {
                return Optional.empty();
            }
            throw new IOException("QA attachment storage metadata read failed: status=" + failure.statusCode()
                    + " code=" + failure.errorCode());
        } catch (RuntimeException failure) {
            if (isMissing(failure)) {
                return Optional.empty();
            }
            throw new IOException("QA attachment storage metadata read failed (" + failureClasses(failure) + ").");
        } catch (Exception failure) {
            if (isMissing(failure)) {
                return Optional.empty();
            }
            throw new IOException("QA attachment storage metadata read failed (" + failureClasses(failure) + ").");
        }
    }

    @Override
    public Optional<ObjectStat> inspect(String objectKey, long maxBytes) throws IOException {
        if (maxBytes < 1 || maxBytes > Integer.MAX_VALUE - 8) {
            throw new IOException("QA attachment inspection bound is invalid.");
        }
        return readObject(objectKey, maxBytes, true);
    }

    @Override
    public Optional<ObjectStat> stat(String objectKey) throws IOException {
        return readObject(objectKey, STAT_READ_MAX_BYTES, false);
    }

    private Optional<ObjectStat> readObject(String objectKey, long maxBytes, boolean collectContent)
            throws IOException {
        ensureConfigured();
        try (var result = client.getObject(GetObjectRequest.newBuilder().bucket(bucket).key(objectKey).build())) {
            BodyRead read;
            try (InputStream body = result.body()) {
                read = readBody(body, maxBytes, collectContent);
            }
            Instant lastModified = toInstant(result.lastModified());
            if (read.overflow()) {
                return Optional.of(new ObjectStat(read.sizeBytes(), result.contentType(), null,
                        read.header(), lastModified, null));
            }
            return Optional.of(new ObjectStat(read.sizeBytes(), result.contentType(), read.checksum(),
                    read.header(), lastModified, read.content()));
        } catch (ServiceException failure) {
            if (isMissing(failure)) {
                return Optional.empty();
            }
            throw new IOException("QA attachment storage read failed: status=" + failure.statusCode()
                    + " code=" + failure.errorCode());
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw new IOException("QA attachment storage read interrupted.");
        } catch (RuntimeException failure) {
            if (isMissing(failure)) {
                return Optional.empty();
            }
            throw new IOException("QA attachment storage read failed (" + failureClasses(failure) + ").");
        } catch (Exception failure) {
            if (isMissing(failure)) {
                return Optional.empty();
            }
            throw new IOException("QA attachment storage read failed (" + failureClasses(failure) + ").");
        }
    }

    private static BodyRead readBody(InputStream body, long maxBytes, boolean collectContent)
            throws IOException {
        MessageDigest digest = sha256();
        byte[] header = new byte[HEADER_BYTES];
        int headerLength = 0;
        long size = 0;
        ByteArrayOutputStream collected = collectContent
                ? new ByteArrayOutputStream((int) Math.min(maxBytes, 64 * 1024)) : null;
        byte[] buffer = new byte[8192];
        boolean overflow = false;
        int read;
        while ((read = body.read(buffer)) >= 0) {
            if (read == 0) {
                continue;
            }
            if (size + read > maxBytes) {
                overflow = true;
                size = maxBytes + 1;
                break;
            }
            digest.update(buffer, 0, read);
            int copy = Math.min(read, HEADER_BYTES - headerLength);
            if (copy > 0) {
                System.arraycopy(buffer, 0, header, headerLength, copy);
                headerLength += copy;
            }
            if (collected != null) {
                collected.write(buffer, 0, read);
            }
            size += read;
        }
        byte[] actualHeader = new byte[headerLength];
        System.arraycopy(header, 0, actualHeader, 0, headerLength);
        if (overflow) {
            return new BodyRead(size, actualHeader, null, null, true);
        }
        byte[] content = collected == null ? new byte[0] : collected.toByteArray();
        return new BodyRead(size, actualHeader, HexFormat.of().formatHex(digest.digest()), content, false);
    }

    private record BodyRead(long sizeBytes, byte[] header, String checksum, byte[] content,
            boolean overflow) { }

    private static MessageDigest sha256() {
        try {
            return MessageDigest.getInstance("SHA-256");
        } catch (NoSuchAlgorithmException missing) {
            throw new IllegalStateException("SHA-256 is unavailable.", missing);
        }
    }

    private static Instant toInstant(Object value) {
        if (value == null) {
            return null;
        }
        if (value instanceof Instant instant) {
            return instant;
        }
        if (value instanceof java.util.Date date) {
            return date.toInstant();
        }
        if (value instanceof OffsetDateTime offsetDateTime) {
            return offsetDateTime.toInstant();
        }
        if (value instanceof ZonedDateTime zonedDateTime) {
            return zonedDateTime.toInstant();
        }
        if (value instanceof Number number) {
            return epochToInstant(number.longValue());
        }
        String text = value.toString().trim();
        if (text.isEmpty()) {
            return null;
        }
        try {
            return Instant.parse(text);
        } catch (DateTimeParseException ignored) {
            // Try the HTTP date format below.
        }
        try {
            return ZonedDateTime.parse(text, DateTimeFormatter.RFC_1123_DATE_TIME).toInstant();
        } catch (DateTimeParseException ignored) {
            // Try an explicit offset format below.
        }
        try {
            return OffsetDateTime.parse(text, DateTimeFormatter.ISO_OFFSET_DATE_TIME).toInstant();
        } catch (DateTimeParseException ignored) {
            // Try a numeric string last.
        }
        if (text.matches("\\d+")) {
            try {
                return epochToInstant(Long.parseLong(text));
            } catch (NumberFormatException ignored) {
                return null;
            }
        }
        return null;
    }

    private static Instant epochToInstant(long value) {
        if (value <= 0) {
            return null;
        }
        return value < 100_000_000_000L ? Instant.ofEpochSecond(value) : Instant.ofEpochMilli(value);
    }

    private static String failureClasses(Throwable failure) {
        StringBuilder names = new StringBuilder();
        Throwable current = failure;
        while (current != null && names.length() < 200) {
            if (names.length() > 0) {
                names.append(" <- ");
            }
            names.append(current.getClass().getSimpleName());
            if (current instanceof ServiceException service) {
                names.append("[status=").append(service.statusCode()).append(",code=")
                        .append(service.errorCode()).append(']');
            }
            current = current.getCause();
        }
        return names.toString();
    }

    @Override
    public Optional<byte[]> read(String objectKey, long sizeBytes) throws IOException {
        ensureConfigured();
        if (sizeBytes < 0 || sizeBytes > Integer.MAX_VALUE) {
            throw new IOException("QA attachment size is not readable.");
        }
        try (var result = client.getObject(GetObjectRequest.newBuilder().bucket(bucket).key(objectKey).build())) {
            byte[] data = new byte[(int) sizeBytes];
            try (InputStream body = result.body()) {
                if (body.readNBytes(data, 0, data.length) != data.length || body.read() != -1) {
                    throw new IOException("QA attachment object size does not match.");
                }
            }
            return Optional.of(data);
        } catch (ServiceException failure) {
            if (isMissing(failure)) {
                return Optional.empty();
            }
            throw new IOException("QA attachment storage read failed.");
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw new IOException("QA attachment storage read interrupted.");
        } catch (RuntimeException failure) {
            if (isMissing(failure)) {
                return Optional.empty();
            }
            throw new IOException("QA attachment storage read failed (" + failureClasses(failure) + ").");
        } catch (Exception failure) {
            throw new IOException("QA attachment storage read failed (" + failureClasses(failure) + ").");
        }
    }

    @Override
    public void delete(String objectKey) throws IOException {
        ensureConfigured();
        try {
            client.deleteObject(DeleteObjectRequest.newBuilder().bucket(bucket).key(objectKey).build());
        } catch (ServiceException failure) {
            if (!isMissing(failure)) {
                throw new IOException("QA attachment storage delete failed.");
            }
        } catch (RuntimeException failure) {
            if (!isMissing(failure)) {
                throw new IOException("QA attachment storage delete failed ("
                        + failureClasses(failure) + ").");
            }
        }
    }

    private static boolean isMissing(Throwable failure) {
        Throwable current = failure;
        while (current != null) {
            if (current instanceof ServiceException service
                    && (service.statusCode() == 404 || "NoSuchKey".equalsIgnoreCase(service.errorCode()))) {
                return true;
            }
            current = current.getCause();
        }
        return false;
    }

    private synchronized void ensureConfigured() {
        if (client != null && signer != null && bucket != null && prefix != null) {
            return;
        }
        OSSClient opened = null;
        OSSClient openedSigner = null;
        try {
            String region = environment.getProperty("OSS_QA_REGION");
            String endpoint = environment.getProperty("OSS_QA_ENDPOINT");
            if (region != null || endpoint != null) {
                region = requiredValue(region, "OSS_QA_REGION");
                endpoint = requiredValue(endpoint, "OSS_QA_ENDPOINT");
            } else {
                region = requiredValue(environment.getProperty("OSS_REGION"), "OSS_REGION");
                endpoint = requiredValue(environment.getProperty("OSS_ENDPOINT"), "OSS_ENDPOINT");
            }
            String id = requiredValue(environment.getProperty("OSS_ACCESS_KEY_ID"), "OSS_ACCESS_KEY_ID");
            String secret = requiredValue(environment.getProperty("OSS_ACCESS_KEY_SECRET"),
                    "OSS_ACCESS_KEY_SECRET");
            String configuredBucket = requiredValue(environment.getProperty("OSS_QA_BUCKET"),
                    "OSS_QA_BUCKET");
            String configuredPrefix = requiredValue(environment.getProperty("OSS_PREFIX"), "OSS_PREFIX");
            String normalizedPrefix = configuredPrefix.replaceAll("^/+|/+$", "");
            if (normalizedPrefix.isBlank()) {
                throw new IllegalArgumentException("QA attachment prefix must not be blank.");
            }
            String browserEndpoint = "https://oss-" + region + ".aliyuncs.com";
            var timeouts = OssConnection.Timeouts.fromProperties(environment::getProperty);
            opened = OssConnection.open(region, endpoint, id, secret, List.of(), timeouts);
            openedSigner = OssConnection.open(region, browserEndpoint, id, secret,
                    List.of("content-length"), timeouts);
            client = opened;
            signer = openedSigner;
            bucket = configuredBucket;
            prefix = normalizedPrefix;
        } catch (RuntimeException unavailable) {
            closeQuietly(openedSigner);
            if (opened != openedSigner) {
                closeQuietly(opened);
            }
            throw QaAttachmentFailure.storageUnavailable();
        }
    }

    private static String requiredValue(String value, String key) {
        if (value == null || value.isBlank()) {
            throw new IllegalArgumentException(key + " must be configured");
        }
        return value;
    }

    @Override
    public synchronized void close() {
        OSSClient primary = client;
        OSSClient signing = signer;
        client = null;
        signer = null;
        closeQuietly(primary);
        if (signing != primary) {
            closeQuietly(signing);
        }
    }

    private static void closeQuietly(OSSClient target) {
        if (target == null) {
            return;
        }
        try {
            target.close();
        } catch (Exception failure) {
            LOG.debug("QA attachment OSS client close failed ({})", failure.getClass().getSimpleName());
        }
    }
}
