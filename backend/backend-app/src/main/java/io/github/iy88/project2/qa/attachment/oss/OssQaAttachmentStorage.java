package io.github.iy88.project2.qa.attachment.oss;

import com.aliyun.sdk.service.oss2.OSSClient;
import com.aliyun.sdk.service.oss2.PresignOptions;
import com.aliyun.sdk.service.oss2.exceptions.ServiceException;
import com.aliyun.sdk.service.oss2.models.DeleteObjectRequest;
import com.aliyun.sdk.service.oss2.models.GetObjectRequest;
import com.aliyun.sdk.service.oss2.models.PutObjectRequest;
import io.github.iy88.project2.oss.OssConnection;
import io.github.iy88.project2.qa.attachment.QaAttachmentFailure;
import io.github.iy88.project2.qa.attachment.QaAttachmentStorage;
import java.io.IOException;
import java.io.InputStream;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Instant;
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

    private final Environment environment;
    private OSSClient client;
    private OSSClient signer;
    private String bucket;
    private String prefix;

    public OssQaAttachmentStorage(Environment environment) {
        this.environment = environment;
    }

    @Override
    public String allocateKey(UUID objectId) {
        ensureConfigured();
        return prefix + "/qa/attachment/original/" + objectId;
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
    public Optional<ObjectStat> stat(String objectKey) throws IOException {
        ensureConfigured();
        try (var result = client.getObject(GetObjectRequest.newBuilder().bucket(bucket).key(objectKey).build())) {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            byte[] header = new byte[HEADER_BYTES];
            int headerLength = 0;
            long size = 0;
            byte[] buffer = new byte[8192];
            try (InputStream body = result.body()) {
                int read;
                while ((read = body.read(buffer)) >= 0) {
                    if (read == 0) {
                        continue;
                    }
                    digest.update(buffer, 0, read);
                    int copy = Math.min(read, HEADER_BYTES - headerLength);
                    if (copy > 0) {
                        System.arraycopy(buffer, 0, header, headerLength, copy);
                        headerLength += copy;
                    }
                    size += read;
                }
            }
            byte[] actualHeader = new byte[headerLength];
            System.arraycopy(header, 0, actualHeader, 0, headerLength);
            return Optional.of(new ObjectStat(size, result.contentType(),
                    HexFormat.of().formatHex(digest.digest()), actualHeader));
        } catch (ServiceException failure) {
            if (isMissing(failure)) {
                return Optional.empty();
            }
            throw new IOException("QA attachment storage read failed: status=" + failure.statusCode()
                    + " code=" + failure.errorCode());
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw new IOException("QA attachment storage read interrupted.");
        } catch (NoSuchAlgorithmException missing) {
            throw new IllegalStateException("SHA-256 is unavailable.", missing);
        } catch (RuntimeException failure) {
            if (isMissing(failure)) {
                return Optional.empty();
            }
            throw new IOException("QA attachment storage read failed (" + failureClasses(failure) + ").");
        } catch (Exception failure) {
            throw new IOException("QA attachment storage read failed (" + failureClasses(failure) + ").");
        }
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
        if (client != null) {
            return;
        }
        try {
            String region = environment.getProperty("OSS_QA_REGION");
            String endpoint = environment.getProperty("OSS_QA_ENDPOINT");
            if (region != null || endpoint != null) {
                region = requiredValue(region, "OSS_QA_REGION");
                endpoint = requiredValue(endpoint, "OSS_QA_ENDPOINT");
            } else {
                region = environment.getRequiredProperty("OSS_REGION");
                endpoint = environment.getRequiredProperty("OSS_ENDPOINT");
            }
            String id = environment.getRequiredProperty("OSS_ACCESS_KEY_ID");
            String secret = environment.getRequiredProperty("OSS_ACCESS_KEY_SECRET");
            String configuredBucket = environment.getRequiredProperty("OSS_QA_BUCKET");
            String configuredPrefix = environment.getRequiredProperty("OSS_PREFIX");
            if (configuredBucket.isBlank() || configuredPrefix.isBlank()) {
                throw new IllegalArgumentException("QA attachment bucket and prefix must be configured.");
            }
            String browserEndpoint = "https://oss-" + region + ".aliyuncs.com";
            OSSClient opened = OssConnection.open(region, endpoint, id, secret);
            OSSClient openedSigner = OssConnection.open(region, browserEndpoint, id, secret,
                    List.of("content-length"));
            client = opened;
            signer = openedSigner;
            bucket = configuredBucket;
            prefix = configuredPrefix.replaceAll("^/+|/+$", "");
            if (prefix.isBlank()) {
                throw new IllegalArgumentException("QA attachment prefix must not be blank.");
            }
        } catch (RuntimeException unavailable) {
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
